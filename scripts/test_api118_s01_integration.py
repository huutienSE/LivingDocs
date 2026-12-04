"""LIV-148: real API-118 create -> API-117 read -> S04 restart -> read, plus negative/rollback paths.
Comments are created through the public API, never seeded by SQL. SQL supplies authority,
Draft/content fixtures and targeted fault injection; not FE, remapping, AI or S02 proof.
"""
import json
import sys
import time
from urllib.error import URLError
from uuid import uuid4
from test_api113_s01_integration import ROOT, request
from test_api115_s01_integration import main

API = "api118"
NEEDS_RESTART = True
COLLECTION = ROOT / "tests/postman/liv148-review-comments-create.postman_collection.json"
SCOPE = "Real Gateway/S01 JWT/API-038/S04 API-118 create and API-117 readback/PostgreSQL/Redis; atomic audit rollback, actual restart, historical anchor, explicit API-120 Return and revocation; controlled SQL authority/Draft/content fixtures; no FE/remap/AI/S02 proof"


def prepare(sql, primary, secondary, hidden, actor, tenant, template, tv):
    sql(f"INSERT INTO document.content_revisions(tenant_id,document_version_id,revision_no,content_ref,editor_identity_id,content_text,content_format) VALUES ('{tenant}','{primary}',1,'controlled://original','{actor}','# Authentication','MARKDOWN');")
    return dict(actorId=actor, foreignTenantVersionId=hidden[0], foreignWorkspaceVersionId=hidden[1],
                foreignRepositoryVersionId=hidden[2], missingVersionId=str(uuid4()))


def run(*, sql, check, newman, variables, authority, secret, tenant, actor, workspace_member, s04, restart_s04):
    gateway, token, version = variables["gatewayUrl"], variables["accessToken"], variables["versionId"]
    variables["s04Url"] = s04
    path = f"/api/v1/document-versions/{version}/review-comments"

    def counts():
        return sql("SELECT (SELECT sum(revision) FROM document.document_versions)||':'||(SELECT count(*) FROM document.review_comments)||':'||(SELECT count(*) FROM document.document_audits)||':'||(SELECT count(*) FROM document.review_decisions)||':'||(SELECT count(*) FROM document.submit_requests)||':'||(SELECT count(*) FROM document.content_revisions);")

    check("Migrations/RLS remain 7/13", sql("SELECT (SELECT count(*) FROM document.flyway_schema_history WHERE success)||':'||(SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace WHERE n.nspname='document' AND c.relkind='r' AND c.relrowsecurity);") == "7:13")
    check("No SQL-seeded comments", sql("SELECT count(*) FROM document.review_comments;") == "0")
    before = list(map(int, counts().split(":")))
    newman("01 Create and read")
    after = list(map(int, counts().split(":")))
    check("Only three comments and three audits were added", after == [before[0], 3, before[2]+3, before[3], before[4], before[5]])
    check("Comment audit links actor, section, correlation and unchanged revisions", sql(f"SELECT count(*) FROM document.document_audits a JOIN document.review_comments c ON a.tenant_id=c.tenant_id AND a.document_version_id=c.document_version_id AND a.metadata->>'commentId'=c.review_comment_id::text WHERE a.document_version_id='{version}' AND a.action='REVIEW_COMMENT_CREATED' AND a.actor_ref=c.actor_identity_id::text AND a.metadata->>'correlationId'='liv148-newman' AND a.previous_state=a.new_state AND a.metadata->>'previousRevision'=a.metadata->>'newRevision' AND a.occurred_at=c.created_at;") == "3")
    expected = request(gateway, path, token)
    check("Three API-created comments readable through Gateway", expected[0] == 200 and expected[2]["data"]["totalElements"] == 3)
    variables["expectedComments"] = json.dumps(expected[2]["data"]["items"], separators=(",", ":"))

    original = secret.read_text()
    try:
        secret.write_text("invalid-workload-test", encoding="ascii")
        r = request(gateway, f"/api/v1/document-versions/{variables['secondaryVersionId']}/review-comments", token,
                    {"message":"Feedback does not require workflow fresh evaluation"})
        check("Feedback-only write uses API-038 without workload/API-039", r[0] == 201)
    finally:
        secret.write_text(original, encoding="ascii")
    before = counts()
    check("Gateway rejects missing JWT for write", request(gateway, path, payload={"message":"unauthenticated"})[0] == 401)
    check("S04 independently rejects tampered JWT for write", request(s04, path, token+"x", {"message":"tampered"})[0] == 401)
    check("JWT failures do not write", counts() == before)

    suffix = uuid4().hex
    function, trigger = "document.fail_comment_audit_"+suffix, "fail_comment_audit_"+suffix
    sql(f"CREATE FUNCTION {function}() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.document_version_id='{version}'::uuid THEN RAISE EXCEPTION 'test audit failure'; END IF; RETURN NEW; END $$; CREATE TRIGGER {trigger} BEFORE INSERT ON document.document_audits FOR EACH ROW EXECUTE FUNCTION {function}();")
    try:
        newman("02 Audit rollback")
        check("Failed audit rolls back flushed comment and leaves all counts unchanged", counts() == before)
    finally:
        sql(f"DROP TRIGGER {trigger} ON document.document_audits; DROP FUNCTION {function}();")

    sql(f"INSERT INTO document.content_revisions(tenant_id,document_version_id,revision_no,content_ref,editor_identity_id,content_text,content_format) VALUES ('{tenant}','{version}',2,'controlled://changed','{actor}','# Different heading','MARKDOWN'); UPDATE document.document_versions SET revision=revision+1 WHERE document_version_id='{version}';")
    before = counts()
    check("Content edit preserves historical comments without remapping", request(gateway, path, token)[2] == expected[2])
    restart_s04()
    actual = None
    for _ in range(20):
        try:
            actual = request(gateway, path, token)
            if actual[0] == 200 or actual[0] < 500:
                break
        except (URLError, TimeoutError, ConnectionError):
            pass
        time.sleep(0.25)
    check("API-created comments survive actual S04 process and pool restart", actual is not None and actual[0] == 200 and actual[2] == expected[2] and counts() == before)
    newman("03 Content edit and restart")
    newman("04 Explicit return")
    check("Only explicit API-120 Return changes workflow, comments unchanged", sql(f"SELECT state||':'||revision||':'||(SELECT count(*) FROM document.review_comments WHERE document_version_id='{version}') FROM document.document_versions WHERE document_version_id='{version}';") == "DRAFT:3:3")
    before = counts()
    repo = variables["repositoryId"]
    sql(f"UPDATE identity.repository_grants SET status='REVOKED',ended_at=now() WHERE repository_connection_id='{repo}';")
    newman("05 Repository revoked")
    sql(f"UPDATE identity.repository_grants SET status='ACTIVE',ended_at=NULL WHERE repository_connection_id='{repo}'; DELETE FROM identity.workspace_role_assignments WHERE workspace_membership_id='{workspace_member}' AND role_code='STAFF';")
    newman("06 Staff revoked")
    authority.terminate()
    authority.wait(timeout=20)
    newman("07 S01 unavailable")
    check("Revoked/outage requests do not write", counts() == before)


if __name__ == "__main__":
    main(scenario=sys.modules[__name__])
