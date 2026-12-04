"""LIV-146: API-121 persisted history, real Return/resubmit, restart and read-scope revocation.

Real Gateway/S01 JWT/API-038/039/S04/PostgreSQL/Redis. Controlled SQL grants/content
and legacy audit fixtures are not production onboarding or authoring/AI integration.
No S02 adapter is installed: protected PASS is tested as fail-closed, not a successful S02 flow.
"""
import json
import sys
import time
from urllib.error import URLError
from uuid import uuid4
from test_api113_s01_integration import ROOT, request
from test_api115_s01_integration import main

API = "api121"
NEEDS_RESTART = True
COLLECTION = ROOT / "tests/postman/liv146-review-history.postman_collection.json"
SCOPE = "Real Gateway/S01 JWT/API-038/039/S04 API-121: persisted submit/Return/resubmit history, restart, stable pagination and DOCUMENT_SCOPE; controlled SQL grants/content fixtures; PASS fail-closed without S02; no FE/AI/authoring proof"


def prepare(sql, primary, secondary, hidden, actor, tenant, template, tv):
    empty = str(uuid4())
    document = sql(f"SELECT document_id FROM document.document_versions WHERE document_version_id='{primary}';")
    sql(f"""INSERT INTO document.content_revisions(tenant_id,document_version_id,revision_no,content_ref,editor_identity_id,created_at) VALUES
('{tenant}','{primary}',1,'controlled://first','{actor}','2026-01-01T00:00:00Z'),
('{tenant}','{primary}',2,'controlled://second','{actor}','2026-01-01T00:00:00Z');
INSERT INTO document.document_versions(document_version_id,tenant_id,document_id,version_no,state,creator_actor_ref) VALUES ('{empty}','{tenant}','{document}',2,'DRAFT','controlled-fixture');""")
    evidence = sql(f"SELECT document_evidence_id FROM document.document_evidence_refs WHERE document_version_id='{primary}' LIMIT 1;")
    return {"emptyVersionId":empty,"actorId":actor,"evidenceId":evidence,
            "foreignTenantVersionId":hidden[0],"foreignWorkspaceVersionId":hidden[1],"foreignRepositoryVersionId":hidden[2],"missingVersionId":str(uuid4())}


def run(*, sql, check, newman, variables, authority, secret, tenant, actor, workspace_member, s04, restart_s04):
    gateway,token,version=variables["gatewayUrl"],variables["accessToken"],variables["versionId"]
    path=f"/api/v1/document-versions/{version}/review-history"
    def fingerprint():
        return sql("SELECT (SELECT sum(revision) FROM document.document_versions) || ':' || (SELECT count(*) FROM document.document_audits) || ':' || (SELECT count(*) FROM document.review_decisions) || ':' || (SELECT count(*) FROM document.submit_requests) || ':' || (SELECT count(*) FROM document.content_revisions);")
    check("S04 migration and RLS counts are 7/13",sql("SELECT (SELECT count(*) FROM document.flyway_schema_history WHERE success)||':'||(SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='document' AND c.relkind='r' AND c.relrowsecurity);")=="7:13")
    before=fingerprint();newman("01 Canonical history")
    check("History GETs do not change version, audit, decision, submit or content rows",fingerprint()==before)
    original=secret.read_text()
    try:
        secret.write_text("invalid-workload-test",encoding="ascii")
        check("History reads do not depend on fresh/workload authorization",request(gateway,path,token)[0]==200)
    finally:secret.write_text(original,encoding="ascii")
    check("Gateway rejects missing JWT",request(gateway,path)[0]==401)
    check("S04 independently rejects tampered JWT",request(s04,path,token+"x")[0]==401)
    newman("02 Return resubmit and blocked PASS")
    result=request(gateway,path,token)
    check("Real Return/resubmit retains all records and blocked PASS adds none",result[0]==200 and result[2]["data"]["totalElements"]==5
          and sql(f"SELECT revision||':'||(SELECT count(*) FROM document.review_decisions WHERE document_version_id='{version}')||':'||(SELECT count(*) FROM document.document_audits WHERE document_version_id='{version}') FROM document.document_versions WHERE document_version_id='{version}';")=="3:1:3")
    variables["expectedHistory"]=json.dumps(result[2]["data"],separators=(",",":"))
    before=fingerprint();restart_s04();persisted=None
    # A Gateway pooled connection can close during restart; wait only for transport recovery.
    for _ in range(20):
        try:
            persisted=request(gateway,path,token)
            if persisted[0]==200:break
            if persisted[0]<500:break
        except (URLError,TimeoutError,ConnectionError):pass
        time.sleep(0.25)
    check("History survives a real S04 process/pool restart without writes",persisted is not None
          and persisted[0]==200 and persisted[2]["data"]==result[2]["data"] and fingerprint()==before)
    newman("03 Persisted after restart")
    sql(f"DELETE FROM identity.workspace_role_assignments WHERE workspace_membership_id='{workspace_member}' AND role_code='STAFF';")
    context=request(gateway,"/api/v1/users/me/access-context",token)[2]["data"]
    grants=context["workspaceGrants"]
    check("Non-Staff effective document reader retains API-038 read scope",any("STAFF" not in g["roles"] and {"DOCUMENT_READ","WORKSPACE_VIEW"}.issubset(g["permissions"]) for g in grants))
    newman("04 Non Staff document reader")
    repository=variables["repositoryId"]
    sql(f"UPDATE identity.repository_grants SET status='REVOKED',ended_at=now() WHERE repository_connection_id='{repository}';")
    newman("05 Revoked repository")
    sql(f"UPDATE identity.repository_grants SET status='ACTIVE',ended_at=NULL WHERE repository_connection_id='{repository}'; DELETE FROM identity.workspace_role_assignments WHERE workspace_membership_id='{workspace_member}';")
    newman("06 Read permission removed")
    authority.terminate();authority.wait(timeout=20);newman("07 S01 unavailable")


if __name__ == "__main__":main(scenario=sys.modules[__name__])
