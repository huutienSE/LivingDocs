"""LIV-149: real S01 JWT/API-038/API-039, Gateway/S04 prose corrections, history and restart.
Controlled SQL seeds authority/Draft/source/content and injects an audit fault. All corrections
go through API-119. Editor evidence is persisted; no Manager API-124, live S02 or FE proof.
"""
import json
import sys
import time
from urllib.error import URLError, HTTPError
from urllib.request import Request, urlopen
from uuid import uuid4
from test_api113_s01_integration import ROOT, request
from test_api115_s01_integration import main

API="api119"
NEEDS_RESTART=True
COLLECTION=ROOT/"tests/postman/liv149-staff-minor-edits.postman_collection.json"
SCOPE="Real S01 JWT/API-038/API-039 Service JWT + Gateway/S04 API-119/PostgreSQL/Redis; correction readback through API-116/117/121, atomic rollback, actual restart, Return/resubmit and editor evidence; SQL authority/Draft/source/content fixtures; no Manager API-124/live S02/FE proof"
ORIGINAL="# Guide\n\nUsers signn in with email.\n\nOther paragraph remains.\n"
FIRST=ORIGINAL.replace("signn","sign")
FINAL=FIRST.replace("email","mail")


def patch(base,path,token,body,etag):
    headers={"Content-Type":"application/json","Accept":"application/json","If-Match":etag,"X-Correlation-ID":"liv149-runner"}
    if token:headers["Authorization"]="Bearer "+token
    req=Request(base+path,data=json.dumps(body).encode(),headers=headers,method="PATCH")
    try:response=urlopen(req,timeout=10)
    except HTTPError as e:response=e
    with response:
        raw=response.read().decode()
        return response.status,dict(response.headers),json.loads(raw) if raw else None


def prepare(sql,primary,secondary,hidden,actor,tenant,template,tv):
    for version in [primary,secondary]:
        # Initial author differs from the editor, proving new editor evidence is produced by the API.
        creator=str(uuid4())
        # Hex keeps fixture LF bytes stable when Windows text-mode stdin normalizes SQL line endings.
        text_hex=ORIGINAL.encode("utf-8").hex()
        sql(f"INSERT INTO document.content_revisions(tenant_id,document_version_id,revision_no,content_ref,editor_identity_id,content_text,content_format) VALUES ('{tenant}','{version}',1,'controlled://original','{creator}',convert_from(decode('{text_hex}','hex'),'UTF8'),'MARKDOWN');")
    return dict(actorId=actor,originalContent=ORIGINAL,firstContent=FIRST,finalContent=FINAL,
                foreignTenantVersionId=hidden[0],foreignWorkspaceVersionId=hidden[1],foreignRepositoryVersionId=hidden[2],missingVersionId=str(uuid4()))


def run(*,sql,check,newman,variables,authority,secret,tenant,actor,workspace_member,s04,restart_s04):
    gateway,token,version=variables["gatewayUrl"],variables["accessToken"],variables["versionId"]
    path=f"/api/v1/document-versions/{version}"
    def counts():
        return sql("SELECT (SELECT sum(revision) FROM document.document_versions)||':'||(SELECT count(*) FROM document.content_revisions)||':'||(SELECT count(*) FROM document.document_audits)||':'||(SELECT count(*) FROM document.review_decisions)||':'||(SELECT count(*) FROM document.review_comments)||':'||(SELECT count(*) FROM document.submit_requests);")
    def editor_count():
        return sql(f"SELECT count(*) FROM document.content_revisions WHERE tenant_id='{tenant}' AND document_version_id='{version}' AND editor_identity_id='{actor}';")
    check("Migrations/RLS remain 7/13",sql("SELECT (SELECT count(*) FROM document.flyway_schema_history WHERE success)||':'||(SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='document' AND c.relkind='r' AND c.relrowsecurity);")=="7:13")
    check("Actor was not an editor before corrections",editor_count()=="0")
    check("Canonical fixture LF bytes match request offset basis",sql(f"SELECT encode(convert_to(content_text,'UTF8'),'hex') FROM document.content_revisions WHERE document_version_id='{version}' AND revision_no=1;")==ORIGINAL.encode("utf-8").hex())
    index=ORIGINAL.index("signn")
    body=dict(baseContentRevisionNo=1,reason="Test fresh guard",corrections=[dict(startOffset=index,endOffset=index+5,expectedText="signn",replacementText="sign")])
    before=counts();original_secret=secret.read_text()
    try:
        secret.write_text("invalid-workload-test",encoding="ascii")
        response=patch(gateway,f"/api/v1/document-versions/{variables['secondaryVersionId']}/staff-edits",token,body,
                         '"'+variables['secondaryVersionId']+':revision-1"')
        check("API-119 requires S01 workload/fresh authorization",response[0]==503 and response[2]["code"]=="AUTHORIZATION_UNAVAILABLE")
    finally:
        secret.write_text(original_secret,encoding="ascii")
    check("Unavailable fresh leaves snapshots/revisions/audit unchanged",counts()==before)
    check("Gateway rejects missing JWT",patch(gateway,path+"/staff-edits",None,body,'"'+version+':revision-1"')[0]==401)
    check("S04 independently rejects tampered JWT",patch(s04,path+"/staff-edits",token+"x",body,'"'+version+':revision-1"')[0]==401)
    before=list(map(int,counts().split(":")));newman("01 Correct and read");after=list(map(int,counts().split(":")))
    check("Only one version increment, snapshot, comment and two audits added",after==[before[0]+1,before[1]+1,before[2]+2,before[3],before[4]+1,before[5]])
    check("Correction stored trusted actor and S01 fresh ALLOW evidence",sql(f"SELECT count(*) FROM document.document_audits a JOIN document.content_revisions c ON c.tenant_id=a.tenant_id AND c.document_version_id=a.document_version_id AND c.content_revision_id::text=a.metadata->>'contentRevisionId' WHERE a.document_version_id='{version}' AND a.action='STAFF_MINOR_EDITED' AND a.actor_ref='{actor}' AND c.editor_identity_id='{actor}' AND a.metadata->'authorization'->>'action'='DOCUMENT_STAFF_REVIEW' AND a.metadata->>'correlationId'='liv149-newman' AND a.occurred_at=c.created_at;")=="1")
    check("Initial snapshot remains immutable",sql(f"SELECT content_text FROM document.content_revisions WHERE document_version_id='{version}' AND revision_no=1;").strip()==ORIGINAL.strip())
    variables["expectedBinding"]=json.dumps(request(gateway,path+"/review-context",token)[2]["data"]["version"]["sourceBinding"],separators=(",",":"))
    before=counts();suffix=uuid4().hex;fn="document.fail_staff_edit_"+suffix;trigger="fail_staff_edit_"+suffix
    sql(f"CREATE FUNCTION {fn}() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.document_version_id='{version}'::uuid THEN RAISE EXCEPTION 'test audit failure'; END IF; RETURN NEW; END $$; CREATE TRIGGER {trigger} BEFORE INSERT ON document.document_audits FOR EACH ROW EXECUTE FUNCTION {fn}();")
    try:
        newman("02 Audit rollback");check("Audit fault rolls back content and forced version increment",counts()==before)
    finally:
        sql(f"DROP TRIGGER {trigger} ON document.document_audits; DROP FUNCTION {fn}();")
    newman("03 Recovery");check("Both corrections preserve editor identity history",editor_count()=="2")
    before=request(gateway,path+"/review-context",token);state=counts();restart_s04();actual=None
    for _ in range(20):
        try:
            actual=request(gateway,path+"/review-context",token)
            if actual[0]==200 or actual[0]<500:break
        except (URLError,TimeoutError,ConnectionError):pass
        time.sleep(0.25)
    check("Corrected context survives actual S04 process and pool restart",actual is not None and actual[0]==200 and actual[2]==before[2] and counts()==state)
    newman("04 Restart persisted")
    sql(f"INSERT INTO identity.workspace_role_assignments(tenant_id,workspace_id,workspace_membership_id,role_code) VALUES ('{tenant}','{variables['workspaceId']}','{workspace_member}','MANAGER');")
    grants=request(gateway,"/api/v1/users/me/access-context",token)[2]["data"]["workspaceGrants"]
    check("Same Identity has Staff and Manager roles",any({"STAFF","MANAGER"}.issubset(g["roles"]) for g in grants))
    newman("05 Return and resubmit")
    check("Editor history is not erased by real Return/resubmit or multi-role",editor_count()=="2" and sql(f"SELECT state||':'||review_stage||':'||revision FROM document.document_versions WHERE document_version_id='{version}';")=="IN_REVIEW:STAFF_REVIEW:5")
    before=counts();repo=variables["repositoryId"]
    sql(f"UPDATE identity.repository_grants SET status='REVOKED',ended_at=now() WHERE repository_connection_id='{repo}';")
    newman("06 Repository revoked")
    sql(f"UPDATE identity.repository_grants SET status='ACTIVE',ended_at=NULL WHERE repository_connection_id='{repo}'; DELETE FROM identity.workspace_role_assignments WHERE workspace_membership_id='{workspace_member}' AND role_code='STAFF';")
    newman("07 Staff revoked")
    authority.terminate();authority.wait(timeout=20);newman("08 S01 unavailable")
    check("Revocation/outage requests never mutate snapshots or audit",counts()==before)


if __name__=="__main__":main(scenario=sys.modules[__name__])
