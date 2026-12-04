"""LIV-147: API-117 via real Gateway/S01/S04/PostgreSQL/Redis and actual S04 restart.
Controlled SQL grants/content/comments are setup, not API-118 create/readback or FE/AI proof.
Historical section references are preserved without invented classification or remapping.
"""
import json
import sys
import time
from urllib.error import URLError
from uuid import uuid4
from test_api113_s01_integration import ROOT, request
from test_api115_s01_integration import main
API = "api117"
NEEDS_RESTART = True
COLLECTION = ROOT / "tests/postman/liv147-review-comments.postman_collection.json"
SCOPE = "Real Gateway/S01 JWT/API-038/S04 API-117/PostgreSQL/Redis; controlled SQL comments/grants/content; historical anchors and restart; no API-118/FE/AI proof"

def prepare(sql, primary, secondary, hidden, actor, tenant, template, tv):
    expected=[]
    for section,message in [("old:auth#v1","Clarify authentication"),(None,"General feedback"),("sec:errors","Add error examples")]:
        comment=str(uuid4()); literal="NULL" if section is None else "'"+section+"'"
        sql(f"INSERT INTO document.review_comments(review_comment_id,tenant_id,document_version_id,actor_identity_id,section_ref,message,created_at) VALUES ('{comment}','{tenant}','{primary}','{actor}',{literal},'{message}','2026-01-01T00:00:00Z');")
        expected.append(dict(id=comment,versionId=primary,actorIdentityId=actor,sectionRef=section,message=message,createdAt="2026-01-01T00:00:00Z"))
    for version in hidden:
        sql(f"INSERT INTO document.review_comments(tenant_id,document_version_id,actor_identity_id,section_ref,message) SELECT tenant_id,document_version_id,'{actor}','old:auth#v1','Foreign confidential feedback' FROM document.document_versions WHERE document_version_id='{version}';")
    sql(f"INSERT INTO document.content_revisions(tenant_id,document_version_id,revision_no,content_ref,editor_identity_id,content_text,content_format) VALUES ('{tenant}','{primary}',1,'controlled://original','{actor}','# Authentication','MARKDOWN');")
    expected.sort(key=lambda x:x["id"])
    return dict(expectedComments=json.dumps(expected,separators=(",",":")),foreignTenantVersionId=hidden[0],foreignWorkspaceVersionId=hidden[1],foreignRepositoryVersionId=hidden[2],missingVersionId=str(uuid4()))

def run(*, sql, check, newman, variables, authority, secret, tenant, actor, workspace_member, s04, restart_s04):
    gateway,token,version=variables["gatewayUrl"],variables["accessToken"],variables["versionId"]
    variables["s04Url"]=s04  # Unsupported methods are checked at S04; Gateway only routes allowlisted methods.
    path=f"/api/v1/document-versions/{version}/review-comments"
    def fingerprint():
        return sql("SELECT (SELECT sum(revision) FROM document.document_versions)||':'||(SELECT count(*) FROM document.review_comments)||':'||(SELECT count(*) FROM document.document_audits)||':'||(SELECT count(*) FROM document.review_decisions)||':'||(SELECT count(*) FROM document.submit_requests)||':'||(SELECT count(*) FROM document.content_revisions);")
    check("Migrations/RLS remain 7/13",sql("SELECT (SELECT count(*) FROM document.flyway_schema_history WHERE success)||':'||(SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='document' AND c.relkind='r' AND c.relrowsecurity);")=="7:13")
    before=fingerprint();newman("01 Canonical comments")
    check("All read/negative requests leave state and history unchanged",fingerprint()==before)
    original=secret.read_text()
    try:
        secret.write_text("invalid-workload-test",encoding="ascii")
        check("GET does not require fresh workload authorization",request(gateway,path,token)[0]==200)
    finally:secret.write_text(original,encoding="ascii")
    check("Gateway rejects missing JWT",request(gateway,path)[0]==401)
    check("S04 independently rejects tampered JWT",request(s04,path,token+"x")[0]==401)
    sql(f"INSERT INTO document.content_revisions(tenant_id,document_version_id,revision_no,content_ref,editor_identity_id,content_text,content_format) VALUES ('{tenant}','{version}',2,'controlled://changed','{actor}','# Different heading','MARKDOWN'); UPDATE document.document_versions SET revision=revision+1 WHERE document_version_id='{version}';")
    before=fingerprint();newman("02 Content changed")
    check("Read preserves historical comments after content edit without writes",fingerprint()==before)
    expected=request(gateway,path,token);restart_s04();actual=None
    for _ in range(20):
        try:
            actual=request(gateway,path,token)
            if actual[0]==200 or actual[0]<500:break
        except (URLError,TimeoutError,ConnectionError):pass
        time.sleep(0.25)
    check("Comments survive real S04 process/pool restart",actual is not None and actual[0]==200 and actual[2]==expected[2] and fingerprint()==before)
    newman("03 Restart persisted")
    sql(f"DELETE FROM identity.workspace_role_assignments WHERE workspace_membership_id='{workspace_member}' AND role_code='STAFF';")
    grants=request(gateway,"/api/v1/users/me/access-context",token)[2]["data"]["workspaceGrants"]
    check("Non-Staff API-038 grant retains document read permission",any("STAFF" not in g["roles"] and {"DOCUMENT_READ","WORKSPACE_VIEW"}.issubset(g["permissions"]) for g in grants))
    newman("04 Non Staff reader")
    repo=variables["repositoryId"]
    sql(f"UPDATE identity.repository_grants SET status='REVOKED',ended_at=now() WHERE repository_connection_id='{repo}';")
    newman("05 Repository revoked")
    sql(f"UPDATE identity.repository_grants SET status='ACTIVE',ended_at=NULL WHERE repository_connection_id='{repo}'; DELETE FROM identity.workspace_role_assignments WHERE workspace_membership_id='{workspace_member}';")
    newman("06 Permission removed")
    authority.terminate();authority.wait(timeout=20);newman("07 S01 unavailable")

if __name__ == "__main__":main(scenario=sys.modules[__name__])
