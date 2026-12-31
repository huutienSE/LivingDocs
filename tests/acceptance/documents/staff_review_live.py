"""Real integration of API-115/116/117/118/119/121, excluding API-120.

Creates input through API-100/105/113; uses actual S01/S02 and service JWTs
issued by their production clients. No SQL candidate/authority fixtures.
Optional operational tests briefly stop dependencies or hold PostgreSQL locks,
always releasing/restarting them in finally blocks. Never calls Staff decisions.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import secrets
import shutil
import subprocess
import tempfile
import time
from urllib.error import URLError
from uuid import UUID, uuid4
from review_queue_live import LiveQueue, ROOT

import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from postman.run import suite_file

CONTENT = "# Overview\n\nThis sentense describes the public service behavior.\n\nThe remaining paragraph stays unchanged during review.\n"
APIS = {"review-context": "API-116", "review-history": "API-121", "review-comments": "API-117", "staff-edits": "API-119"}


class StaffIntegration(LiveQueue):
    def __init__(self, values, ca_file, output):
        super().__init__(values, ca_file, output)
        self.report.update({"scope": "API-115/116/117/118/119/121 actual integration; API-120 excluded",
            "coveredApis": ["API-115", "API-116", "API-117", "API-118", "API-119", "API-121"],
            "requests": [], "coverage": {}, "operational": [], "limits": []})

    def request(self, base, path, token=None, body=None, headers=None, method=None):
        if "/staff-decisions" in path:
            raise ValueError("Staff Decision API is outside this integration scope")
        started = time.monotonic()
        result = super().request(base, path, token, body, headers, method)
        method = method or ("POST" if body is not None else "GET")
        segment = path.split("?", 1)[0].rsplit("/", 1)[-1]
        api = "API-115" if segment == "review-queue" else APIS.get(segment, "prerequisite")
        if segment == "review-comments" and method == "POST":
            api = "API-118"
        self.report["requests"].append({"api": api, "method": method, "path": path, "status": result[0],
            "code": result[1].get("code"), "durationMs": round((time.monotonic() - started) * 1000)})
        return result

    def api(self, version, suffix, method="GET", body=None, token=None, headers=None, base=None):
        return self.request(base or self.v["gatewayUrl"], "/api/v1/document-versions/" + version + "/" + suffix,
            self.staff if token is None else token, body, headers, method)

    def good(self, name, response, status=200, code=None):
        s, b, h = response
        self.check(name, s == status and (code is None or b.get("code") == code)
            and h.get("x-correlation-id") == self.run_id and h.get("cache-control") == "no-store")
        return b.get("data"), h

    def problem(self, name, response, status):
        s, b, h = response
        self.check(name, s == status and b.get("status") == status and bool(b.get("code"))
            and b.get("correlationId") == self.run_id and "application/problem+json" in h.get("content-type", ""))

    def docker(self, *args):
        r = subprocess.run(["docker", *args], capture_output=True, timeout=90)
        if r.returncode:
            raise RuntimeError("Docker operation failed; raw output suppressed")
        return r.stdout

    def database(self, query):
        inspected = json.loads(self.docker("inspect", self.v["postgresContainer"]))[0]
        env = dict(x.split("=", 1) for x in inspected["Config"]["Env"] if "=" in x)
        command = ["docker", "exec", "-i", self.v["postgresContainer"], "psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1",
            "-U", env["POSTGRES_USER"], "-d", env.get("POSTGRES_DB", "livingdocs")]
        if query is None:
            return command
        r = subprocess.run(command, input=query.encode(), capture_output=True, timeout=20)
        if r.returncode:
            directory = Path(self.v["privateSetupDirectory"])
            directory.mkdir(parents=True, exist_ok=True)
            (directory / "db-readback-error.log").write_bytes(r.stderr)
            raise RuntimeError("Read-only DB evidence failed; raw output suppressed")
        return json.loads(r.stdout)

    def state(self):
        ids = ",".join("'" + str(UUID(x["versionId"])) + "'" for x in self.report["resources"])
        return self.database(f"""BEGIN READ ONLY;
SELECT coalesce(json_agg(x ORDER BY version_id),'[]'::json) FROM (
 SELECT v.document_version_id AS version_id,v.state,v.review_stage,v.revision,v.source_sha,
 v.template_version_id,v.source_target_kind,v.source_target_ref,v.source_config_revision,
 (SELECT count(*) FROM document.submit_requests s WHERE s.document_version_id=v.document_version_id) submissions,
 (SELECT count(*) FROM document.review_decisions d WHERE d.document_version_id=v.document_version_id) decisions,
 (SELECT coalesce(json_agg(json_build_object('id',c.review_comment_id,'actor',c.actor_identity_id,
 'sectionRef',c.section_ref,'message',c.message,'createdAt',c.created_at) ORDER BY c.created_at,c.review_comment_id),'[]'::json)
 FROM document.review_comments c WHERE c.document_version_id=v.document_version_id) comments,
 (SELECT coalesce(json_agg(json_build_object('id',c.content_revision_id,'revision',c.revision_no,
 'editor',c.editor_identity_id,'content',c.content_text,'format',c.content_format) ORDER BY c.revision_no),'[]'::json)
 FROM document.content_revisions c WHERE c.document_version_id=v.document_version_id) contents,
 (SELECT coalesce(json_agg(json_build_object('id',a.document_audit_id,'action',a.action,'actor',a.actor_ref)
 ORDER BY a.occurred_at,a.document_audit_id),'[]'::json) FROM document.document_audits a WHERE a.document_id=v.document_id) audits
 FROM document.document_versions v WHERE v.document_version_id IN ({ids})
) x; COMMIT;""")

    def version_state(self, version):
        return next(x for x in self.state() if x["version_id"] == version)

    def context(self, version):
        return self.good("API-116 context loaded", self.api(version, "review-context"), code="REVIEW_CONTEXT_LOADED")

    def create(self, label, submit=True):
        doc = self.mutation("/api/v1/workspaces/" + self.v["workspaceId"] + "/documents", self.developer,
            {"title": self.run_id + "-" + label, "collectionId": self.v["collectionId"],
             "repositoryConnectionId": self.v["repositoryConnectionId"]}, 201, self.run_id + "-doc-" + label)
        draft = self.mutation("/api/v1/documents/" + doc["documentId"] + "/versions", self.developer,
            {"content": CONTENT, "contentFormat": "MARKDOWN", "targetKind": "TRACKED_BRANCH",
             "targetRef": self.v["targetRef"], "sourceRelationship": "CODE_RELATED"}, 201, self.run_id + "-draft-" + label)
        draft["label"] = label
        self.report["resources"].append(draft)
        self.save()
        if submit:
            self.mutation("/api/v1/document-versions/" + draft["versionId"] + "/submit", self.developer,
                {"note": "Staff integration input"}, 200, self.run_id + "-submit-" + label, draft["revision"])
        return draft["versionId"]

    def correction(self, context, expected="sentense", replacement="sentence"):
        start = context["content"].index(expected)
        # Java contract uses UTF-16 offsets, not Python Unicode code-point offsets.
        offset = len(context["content"][:start].encode("utf-16-le")) // 2
        return {"baseContentRevisionNo": context["contentRevisionNo"], "reason": "Correct one prose typo",
                "corrections": [{"startOffset": offset, "endOffset": offset + len(expected.encode("utf-16-le")) // 2,
                                 "expectedText": expected, "replacementText": replacement}]}

    def run(self, faults=False, provision=False):
        self.ready(self.v["directS04Url"])
        self.ready(self.v["s01Base"])
        self.ready(self.v["s02Base"])
        self.staff, self.developer = self.login("staff"), self.login("developer")
        s, b, _ = self.request(self.v["s01Base"], "/api/v1/users/me/access-context", self.staff)
        self.report["authorityContext"] = b.get("data")
        self.check("actual Staff repository scope", s == 200 and any(
            g["workspaceId"] == self.v["workspaceId"] and self.v["repositoryConnectionId"] in g["repositoryIds"]
            and "STAFF" in g["roles"] and "DOCUMENT_READ" in g["permissions"] for g in b.get("data", {}).get("workspaceGrants", [])))
        self.staff_id = b["data"]["identityId"]
        self.main = self.create("main")
        self.draft = self.create("draft-negative", submit=False)
        self.newman_version = self.create("newman")
        self.happy()
        self.negatives()
        self.extra_negatives()
        self.concurrent()
        if provision:
            self.revocation()
        if faults:
            self.outages()
            self.db_failures()
            self.restart()
        self.report["dbReadback"] = self.state()
        self.report["limits"] = [
            "API-120 excluded; no PASS/Return request or decision evidence in this run.",
            "S03 severity producer and positive template/approved-baseline data unavailable in this real input flow.",
            "No FE, load/SLA or cross-service atomic revoke guarantee claimed.",
            "No real foreign-tenant/repository candidate created; resource-scope isolation also has component coverage.",
            "API-124 Manager approval not available in this runtime; persisted editor identity is verified, live final-approval rejection is not claimed."]
        self.report["completedAt"] = datetime.now(timezone.utc).isoformat()
        self.save()

    def happy(self):
        items = self.items()
        self.check("API-115 submitted versions visible and Draft absent", self.main in items and self.newman_version in items and self.draft not in items)
        context, headers = self.context(self.main)
        self.check("API-116 canonical content, evidence and submission", context["content"] == CONTENT
            and context["version"]["revision"] == 1 and context["submittedAt"] and context["submittedBy"]
            and bool(context["evidence"]) and all(UUID(e["ref"]) for e in context["evidence"]))
        self.check("API-116 strong ETag", headers["etag"].startswith('"') and ":context-" in headers["etag"])
        for tag in (headers["etag"], "W/" + headers["etag"], "*"):
            s, b, _ = self.api(self.main, "review-context", headers={"If-None-Match": tag})
            self.check("API-116 conditional GET 304", s == 304 and not b)
        comments, _ = self.good("API-117 initially empty", self.api(self.main, "review-comments"))
        self.check("API-117 empty total", comments["items"] == [] and comments["totalElements"] == 0)
        state = self.version_state(self.main)
        created = []
        for section, message in [("#overview", "Please clarify the service behavior."), (None, "Feedback without a section."),
                                 ("legacy-section:v1", "Yeu cau chinh sua chi la feedback.")]:
            c, _ = self.good("API-118 create actual feedback", self.api(self.main, "review-comments", "POST",
                {"sectionRef": section, "message": message}), 201, "REVIEW_COMMENT_CREATED")
            self.check("API-118 server actor and opaque section", c["versionId"] == self.main and c["actorIdentityId"] == self.staff_id
                and c["sectionRef"] == section and c["message"] == message and bool(c["createdAt"]))
            created.append(c)
        after = self.version_state(self.main)
        self.check("API-118 comments and audit only", after["revision"] == state["revision"] and after["state"] == state["state"]
            and after["review_stage"] == state["review_stage"] and after["contents"] == state["contents"]
            and after["decisions"] == state["decisions"] == 0 and len(after["comments"]) == 3
            and len(after["audits"]) == len(state["audits"]) + 3)
        listing, _ = self.good("API-117 reads API-118 output", self.api(self.main, "review-comments"))
        self.check("API-117 exact message/section/actor/time readback", {x["id"]: x for x in listing["items"]} == {x["id"]: x for x in created})
        pages = []
        for page in range(3):
            data, _ = self.good("API-117 stable page", self.api(self.main, f"review-comments?page={page}&size=1"))
            self.check("API-117 page total", data["totalElements"] == 3 and len(data["items"]) == 1)
            pages.extend(data["items"])
        self.check("API-117 no duplicate or missing comments", pages == listing["items"])
        response = self.api(self.main, "staff-edits", "PATCH", self.correction(context), headers={"If-Match": headers["etag"]})
        edited, h = self.good("API-119 accepts API-116 ETag", response, code="STAFF_MINOR_EDITED")
        new, new_h = self.context(self.main)
        after_edit = self.version_state(self.main)
        self.check("API-119 content/revision/editor atomic readback", new["content"] == CONTENT.replace("sentense", "sentence")
            and new["contentRevisionNo"] == 2 and new["version"]["revision"] == 2 and edited["revision"] == 2
            and after_edit["contents"][-1]["editor"] == self.staff_id and len(after_edit["contents"]) == 2
            and len(after_edit["audits"]) == len(after["audits"]) + 1)
        self.check("API-119 preserves source/template and Staff stage", after_edit["source_sha"] == state["source_sha"]
            and after_edit["source_config_revision"] == state["source_config_revision"]
            and after_edit["template_version_id"] == state["template_version_id"]
            and new["version"]["state"] == "IN_REVIEW" and new["version"]["reviewStage"] == "STAFF_REVIEW"
            and new_h["etag"] != headers["etag"] and h.get("etag"))
        s, b, _ = self.api(self.main, "review-context", headers={"If-None-Match": headers["etag"]})
        self.check("API-116 changed representation rejects old validator", s == 200 and b["data"] == new)
        again, _ = self.good("API-117 after minor edit", self.api(self.main, "review-comments"))
        self.check("API-117 keeps historical anchors without remap", again == listing)
        history, _ = self.good("API-121 reads edits and comments", self.api(self.main, "review-history"))
        self.check("API-121 revision/stage and editor attribution", history["revision"] == 2 and history["reviewStage"] == "STAFF_REVIEW"
            and any(x["action"] == "STAFF_MINOR_EDITED" and x["actorRef"] == self.staff_id for x in history["items"]))
        all_history = []
        for page in range(history["totalElements"]):
            d, _ = self.good("API-121 stable history page", self.api(self.main, f"review-history?page={page}&size=1"))
            self.check("API-121 history total", d["totalElements"] == history["totalElements"])
            all_history.extend(d["items"])
        self.check("API-121 history no duplicate/lost rows", all_history == history["items"]
            and len({x["id"] for x in all_history}) == len(all_history))
        self.baseline_comments = listing
        self.report["coverage"]["happy"] = "API-created input, all six endpoints, conditional ETag, comment readback, minor edit and chronological history"

    def endpoints(self, version=None):
        v = version or self.main
        context, h = self.context(v)
        return [("API-115", "GET", "/api/v1/review-queue", None, {}),
            ("API-116", "GET", f"/api/v1/document-versions/{v}/review-context", None, {}),
            ("API-117", "GET", f"/api/v1/document-versions/{v}/review-comments", None, {}),
            ("API-118", "POST", f"/api/v1/document-versions/{v}/review-comments", {"message": "Operational probe"}, {}),
            ("API-119", "PATCH", f"/api/v1/document-versions/{v}/staff-edits", self.correction(context, "service", "system"), {"If-Match": h["etag"]}),
            ("API-121", "GET", f"/api/v1/document-versions/{v}/review-history", None, {})]

    def negatives(self):
        before = self.state()
        endpoints = self.endpoints()
        for api, method, path, body, headers in endpoints:
            for base in (self.v["gatewayUrl"], self.v["directS04Url"]):
                for token in (None, "invalid.jwt.signature"):
                    result = self.request(base, path, token, body, headers, method)
                    self.check(api + " JWT denied at " + base, result[0] == 401)
                    if base == self.v["directS04Url"]:
                        self.problem(api + " direct authentication Problem", result, 401)
                    elif not result[1].get("code"):
                        finding = "Gateway 401 has no RFC9457 Problem body"
                        if finding not in self.report["externalFindings"]: self.report["externalFindings"].append(finding)
            result = self.request(self.v["gatewayUrl"], path, self.developer, body, headers, method)
            if api in ("API-117", "API-121"):
                self.good(api + " Developer with document read is allowed", result)
            else:
                self.problem(api + " Developer denied Staff action", result, 403)
        for prefix in ("noTenant", "deniedStaff"):
            token = self.login(prefix)
            for api, method, path, body, headers in endpoints:
                self.problem(api + " " + prefix + " denied", self.request(self.v["gatewayUrl"], path, token, body, headers, method), 403)
        for suffix in ("review-context", "review-comments", "review-history"):
            self.problem(suffix + " inaccessible UUID", self.api(str(uuid4()), suffix), 404)
            self.problem(suffix + " invalid version UUID", self.api("not-a-uuid", suffix), 400)
            for q in ("foo=bar", "size=0", "size=1&size=2"):
                self.problem(suffix + " invalid query " + q, self.api(self.main, suffix + "?" + q), 400)
        for section, message in [("", "Message"), (" " * 3, "Message"), ("x" * 256, "Message"), (None, ""),
                                 (None, " \t"), (None, "x" * 10001), (None, "invalid\u0000text"), (None, 42)]:
            self.problem("API-118 invalid payload", self.api(self.main, "review-comments", "POST", {"sectionRef": section, "message": message}), 400)
        self.problem("API-118 actor spoofing rejected", self.api(self.main, "review-comments", "POST", {"message": "Feedback", "actorIdentityId": self.staff_id}), 400)
        self.problem("API-118 query rejected", self.api(self.main, "review-comments?foo=bar", "POST", {"message": "Feedback"}), 400)
        context, h = self.context(self.main)
        correction = self.correction(context, "public", "documented")
        for etag, status in [(None, 428), ("W/" + h["etag"], 400), ('"bad"', 400),
                             (f'"{self.main}:revision-1"', 412), (f'"{self.draft}:revision-2"', 412)]:
            self.problem("API-119 ETag guard", self.api(self.main, "staff-edits", "PATCH", correction,
                headers={} if etag is None else {"If-Match": etag}), status)
        altered = json.loads(json.dumps(correction)); altered["baseContentRevisionNo"] = 1
        self.problem("API-119 stale content snapshot", self.api(self.main, "staff-edits", "PATCH", altered, headers={"If-Match": h["etag"]}), 412)
        altered = json.loads(json.dumps(correction)); altered["corrections"][0]["replacementText"] = "public"
        self.problem("API-119 no-op denied", self.api(self.main, "staff-edits", "PATCH", altered, headers={"If-Match": h["etag"]}), 422)
        altered = self.correction(context, "Overview", "Introduction")
        self.problem("API-119 heading edit denied", self.api(self.main, "staff-edits", "PATCH", altered, headers={"If-Match": h["etag"]}), 422)
        altered = json.loads(json.dumps(correction)); altered["corrections"].append(dict(altered["corrections"][0]))
        self.problem("API-119 overlapping edits denied", self.api(self.main, "staff-edits", "PATCH", altered, headers={"If-Match": h["etag"]}), 422)
        altered = json.loads(json.dumps(correction)); altered["sourceSha"] = "a" * 40
        self.problem("API-119 binding spoofing denied", self.api(self.main, "staff-edits", "PATCH", altered, headers={"If-Match": h["etag"]}), 400)
        self.problem("API-118 Draft state denied", self.api(self.draft, "review-comments", "POST", {"message": "Not in review"}), 409)
        self.problem("API-119 Draft state denied", self.api(self.draft, "staff-edits", "PATCH", self.correction({"content": CONTENT, "contentRevisionNo": 1}),
            headers={"If-Match": f'"{self.draft}:revision-0"'}), 409)
        self.check("all denied reads/writes leave canonical DB unchanged", before == self.state())
        self.report["negativeDbUnchanged"] = True

    def concurrent(self):
        context, h = self.context(self.main)
        body = self.correction(context, "public", "documented")
        before = self.version_state(self.main)
        with ThreadPoolExecutor(max_workers=2) as pool:
            futures = [pool.submit(self.api, self.main, "staff-edits", "PATCH", body, None, {"If-Match": h["etag"]}) for _ in range(2)]
            results = [f.result() for f in futures]
        self.check("API-119 concurrent edits one commit and one stale", sorted(r[0] for r in results) == [200, 412])
        after = self.version_state(self.main)
        self.check("API-119 concurrent single revision/content/audit", after["revision"] == before["revision"] + 1
            and len(after["contents"]) == len(before["contents"]) + 1 and len(after["audits"]) == len(before["audits"]) + 1)
        with ThreadPoolExecutor(max_workers=2) as pool:
            futures = [pool.submit(self.api, self.main, "review-comments", "POST", {"sectionRef": "historical-anchor", "message": "Concurrent feedback " + str(i)}) for i in range(2)]
            results = [f.result() for f in futures]
        self.check("API-118 concurrent feedback both persisted", [r[0] for r in results] == [201, 201]
            and len({r[1]["data"]["id"] for r in results}) == 2)
        final = self.version_state(self.main)
        self.check("API-118 concurrent feedback preserves revision", final["revision"] == after["revision"]
            and len(final["comments"]) == len(after["comments"]) + 2 and len(final["audits"]) == len(after["audits"]) + 2)

    def extra_negatives(self):
        before = self.state()
        self.read_checks([self.main, self.newman_version])
        for api, method, path, body, headers in self.endpoints():
            self.problem(api + " response media rejected", self.request(self.v["gatewayUrl"], path, self.staff,
                body, {**headers, "Accept": "text/plain"}, method), 406)
            if method in ("POST", "PATCH"):
                self.problem(api + " request media rejected", self.request(self.v["gatewayUrl"], path, self.staff,
                    body, {**headers, "Content-Type": "text/plain"}, method), 415)
            self.problem(api + " unsupported method direct S04", self.request(self.v["directS04Url"], path,
                self.staff, None, method="DELETE"), 405)
            if api in ("API-115", "API-116", "API-118", "API-119"):
                self.problem(api + " role/scope headers cannot elevate Developer", self.request(self.v["gatewayUrl"], path,
                    self.developer, body, {**headers, "X-Role": "STAFF", "X-Tenant-ID": self.v["tenantId"],
                    "X-Workspace-ID": self.v["workspaceId"]}, method), 403)
        context, h = self.context(self.main)
        altered = self.correction(context, "service", "system");altered["baseContentRevisionNo"] = str(altered["baseContentRevisionNo"])
        self.problem("API-119 numeric string is not coerced", self.api(self.main, "staff-edits", "PATCH", altered,
            headers={"If-Match": h["etag"]}), 400)
        for version in (self.draft,):
            d, _ = self.good("API-117 different version stays empty", self.api(version, "review-comments"))
            self.check("API-117 no cross-version comment leak", d["items"] == [] and d["totalElements"] == 0)
            history, _ = self.good("API-121 different version history", self.api(version, "review-history"))
            self.check("API-121 no cross-version edit event", not any(x["action"] == "STAFF_MINOR_EDITED" for x in history["items"]))
        self.check("supplemental query/media/scope reads and denials do not mutate", self.state() == before)

    def ready(self, base, seconds=120):
        started = time.monotonic()
        while time.monotonic() - started < seconds:
            try:
                if self.request(base, "/actuator/health")[0] == 200:
                    return
            except (URLError, TimeoutError, ConnectionError):
                pass
            time.sleep(1)
        raise RuntimeError("Service health deadline exceeded")

    def recover_access(self):
        started = time.monotonic(); probes = []
        while time.monotonic() - started < 90:
            result = self.queue(self.staff, {"workspaceId": self.v["workspaceId"], "size": 1})
            probes.append({"status": result[0], "code": result[1].get("code")})
            if result[0] == 200:
                self.report["operational"].append({"recoveryProbes": probes, "elapsedMs": round((time.monotonic()-started)*1000)})
                return
            time.sleep(1)
        raise RuntimeError("Effective access did not recover")

    def outages(self):
        for key, base in (("s01Container", "s01Base"), ("s02Container", "s02Base")):
            endpoints = self.endpoints(); before = self.state(); results = []
            try:
                self.docker("stop", self.v[key])
                for api, method, path, body, headers in endpoints:
                    result = self.request(self.v["gatewayUrl"], path, self.staff, body, headers, method)
                    expected = (503,) if key == "s01Container" else (403, 503)
                    self.check(api + " fail closed during " + key, result[0] in expected and result[1].get("code"))
                    self.problem(api + " outage Problem", result, result[0])
                    results.append({"api": api, "status": result[0], "code": result[1].get("code")})
                self.check(key + " outage no mutation", self.state() == before)
                self.report["operational"].append({"dependency": key, "results": results, "dbUnchanged": True})
            finally:
                self.docker("start", self.v[key])
                self.ready(self.v[base])
            self.recover_access()
            self.check(key + " recovery no mutation", self.state() == before)

    def lock(self, table):
        if table not in ("document.document_versions", "document.document_audits"):
            raise ValueError("Unsupported fault lock")
        process = subprocess.Popen(self.database(None), stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            text=True, encoding="utf-8", bufsize=1)
        mode = "ACCESS EXCLUSIVE" if table.endswith("document_versions") else "SHARE"
        process.stdin.write(f"BEGIN; LOCK TABLE {table} IN {mode} MODE; SELECT 'LOCK_READY';\n")
        process.stdin.flush()
        if process.stdout.readline().strip() != "LOCK_READY":
            process.kill();raise RuntimeError("Fault lock failed")
        return process

    def unlock(self, process):
        try:
            process.stdin.write("ROLLBACK;\n\\q\n");process.stdin.flush();process.communicate(timeout=10)
        except Exception:
            process.kill();process.communicate(timeout=10)

    def db_failures(self):
        before = self.state(); keeper = self.lock("document.document_versions")
        try:
            for suffix in ("review-context", "review-comments", "review-history"):
                self.problem(suffix + " DB timeout sanitized", self.api(self.main, suffix), 500)
            self.problem("API-115 DB timeout sanitized", self.queue(self.staff), 500)
        finally:
            self.unlock(keeper)
        self.check("DB read timeout no mutation and recovery", before == self.state())
        self.context(self.main)
        context, h = self.context(self.main)
        endpoints = [("API-118", "review-comments", "POST", {"message": "Rollback probe"}, {}),
            ("API-119", "staff-edits", "PATCH", self.correction(context, "documented", "published"), {"If-Match": h["etag"]})]
        for api, suffix, method, body, headers in endpoints:
            before = self.state();keeper = self.lock("document.document_audits")
            try:
                self.problem(api + " audit failure returns sanitized 500", self.api(self.main, suffix, method, body, headers=headers), 500)
            finally:
                self.unlock(keeper)
            self.check(api + " rollback includes earlier writes", before == self.state())
            self.good(api + " recovery commits once", self.api(self.main, suffix, method, body, headers=headers), 201 if api == "API-118" else 200)
        self.report["operational"].append({"fault": "S04 table locks/read timeouts and late audit-write failure", "rollbackVerified": True,
            "setup": "Temporary locks only; no SQL INSERT/UPDATE or fixtures"})

    def restart(self):
        before = self.state()
        snapshots = {suffix: self.api(self.main, suffix)[1] for suffix in ("review-context", "review-comments", "review-history")}
        self.docker("restart", self.v["s04Container"])
        self.ready(self.v["directS04Url"])
        self.recover_access()
        for suffix, expected in snapshots.items():
            self.check(suffix + " persisted after S04 restart", self.api(self.main, suffix)[1] == expected)
        self.check("S04 restart preserves canonical content/comments/audits", self.state() == before)

    def revocation(self):
        directory = Path(self.v["privateSetupDirectory"])
        directory.mkdir(parents=True, exist_ok=True)
        account_file = directory / "dedicated-staff-credentials.json"
        if account_file.exists():
            account = json.loads(account_file.read_text(encoding="utf-8-sig"))
        else:
            account = {"email": "staff.integration." + uuid4().hex + "@livingdocs.test", "password": secrets.token_urlsafe(28)}
            s, b, _ = self.request(self.v["s01Base"], "/api/v1/auth/register", body=account)
            self.check("S01 register isolated Staff identity", s == 201)
            account["identityId"] = b["data"]["identityId"]
            account_file.write_text(json.dumps(account), encoding="utf-8")
        self.v["isolatedEmail"], self.v["isolatedPassword"] = account["email"], account["password"]
        isolated = self.login("isolated")
        operator = self.login("grantOperator")
        base = "/api/v1/tenants/" + self.v["tenantId"] + "/workspaces/" + self.v["workspaceId"]
        def s01(path, token=self.staff, method="GET", body=None, headers=None):
            s, b, _ = self.request(self.v["s01Base"], path, token, body, headers, method)
            self.check("S01 actual provisioning " + path.rsplit("/", 1)[-1], s in (200, 201, 202))
            return b["data"]
        def membership():
            return next((m for m in s01(base + "/memberships") if m["identityId"] == account["identityId"]), None)
        member = membership()
        if not member:
            s01("/api/v1/tenants/" + self.v["tenantId"] + "/invitations", method="POST", body={"email": account["email"]})
            invitations = s01("/api/v1/users/me/tenant-invitations", isolated)
            invite = next(x for x in invitations if x["tenantId"] == self.v["tenantId"] and x["status"] == "PENDING")
            accepted = s01("/api/v1/users/me/tenant-invitations/" + invite["invitationId"] + "/accept", isolated, "POST", {})
            member = s01(base + "/memberships", method="POST", body={"tenantMembershipId": accepted["membershipId"]})
        def roles(codes):
            m = membership()
            return s01(base + "/memberships/" + m["workspaceMembershipId"] + "/roles", method="PUT",
                body={"roleCodes": codes}, headers={"If-Match": '"' + str(m["roleSetVersion"]) + '"'})
        if member["roleCodes"] != ["STAFF"]:
            roles(["STAFF"])
        def request_grant():
            return s01(base + "/repository-grants", operator, "POST", {"workspaceMembershipId": member["workspaceMembershipId"],
                "repositoryConnectionId": self.v["repositoryConnectionId"], "provenance": "Isolated real Staff API integration verification"},
                {"Idempotency-Key": str(uuid4())})
        grants = s01(base + "/repository-grants")
        grant = next((g for g in grants if g["workspaceMembershipId"] == member["workspaceMembershipId"]
            and g["repositoryConnectionId"] == self.v["repositoryConnectionId"] and g["status"] == "ACTIVE"), None)
        if grant is None:
            grant = request_grant()
        grant = s01(base + "/repository-grants/" + grant["grantId"] + "/verify", method="POST", body={})
        self.check("isolated repository grant VERIFIED through S01/S02", grant["effective"] and grant["verificationStatus"] == "VERIFIED")
        self.good("isolated Staff can read context before revoke", self.api(self.main, "review-context", token=isolated))
        endpoints = self.endpoints();before = self.state()
        try:
            roles([])
            for api, method, path, body, headers in endpoints:
                self.problem(api + " actual revoked role denies existing JWT", self.request(self.v["gatewayUrl"], path, isolated, body, headers, method), 403)
            self.check("actual role revoke denies without S04 mutation", before == self.state())
        finally:
            roles(["STAFF"])
        self.good("isolated Staff access restored", self.api(self.main, "review-context", token=isolated))
        self.report["operational"].append({"realRevocation": "Dedicated identity role removed/restored through S01 HTTP; existing B/C roles unchanged",
            "identityId": account["identityId"], "grantId": grant["grantId"], "scope": "Request-boundary revocation, not revoke-between-evaluate-and-commit atomicity"})
        before = self.state()
        try:
            revoked = s01(base + "/repository-grants/" + grant["grantId"] + "/revoke", method="POST", body={})
            self.check("real repository grant revoked through S01", revoked["status"] == "REVOKED" and not revoked["effective"])
            for api, method, path, body, headers in endpoints:
                self.problem(api + " revoked repository grant denies existing JWT", self.request(self.v["gatewayUrl"], path,
                    isolated, body, headers, method), 403)
            self.check("repository grant revocation denies without S04 mutation", self.state() == before)
        finally:
            restored = request_grant()
            restored = s01(base + "/repository-grants/" + restored["grantId"] + "/verify", method="POST", body={})
            self.check("replacement repository grant verified through real S02", restored["effective"] and restored["verificationStatus"] == "VERIFIED")
        self.good("isolated Staff repository access restored", self.api(self.main, "review-context", token=isolated))
        self.report["operational"].append({"realRepositoryGrantRevocation": True, "identityId": account["identityId"],
            "revokedGrantId": grant["grantId"], "restoredGrantId": restored["grantId"], "dbUnchanged": before == self.state()})


def newman(runner, ca_file):
    npx = shutil.which("npx.cmd") or shutil.which("npx")
    if not npx: raise RuntimeError("Node/npm npx required")
    with tempfile.TemporaryDirectory(prefix="staff-live-newman-") as tmp:
        tmp = Path(tmp);env = tmp / "private.json";raw = tmp / "raw.json"
        values = {"gatewayUrl": runner.v["gatewayUrl"], "accessToken": runner.staff, "staffIdentityId": runner.staff_id,
            "workspaceId": runner.v["workspaceId"], "versionId": runner.newman_version}
        env.write_text(json.dumps({"values": [{"key": k, "value": v, "enabled": True} for k, v in values.items()]}), encoding="utf-8")
        collection = suite_file("review", "Staff live integration")
        process = subprocess.run([npx, "--yes", "newman@6.2.3", "run", str(collection), "--environment", str(env),
            "--ssl-extra-ca-certs", str(ca_file.resolve()), "--timeout-request", "40000", "--timeout", "240000",
            "--reporters", "json", "--reporter-json-export", str(raw)], capture_output=True, timeout=260)
        if not raw.exists(): raise RuntimeError("Newman report missing; raw diagnostics suppressed")
        run = json.loads(raw.read_text(encoding="utf-8-sig"))["run"]
        runner.report["newman"] = {"exitCode": process.returncode, "stats": run["stats"], "failureCount": len(run["failures"]),
            "checks": [{"name": e["item"]["name"], "status": e.get("response", {}).get("code"),
                "assertions": [{"name": a["assertion"], "passed": not a.get("error")} for a in e.get("assertions", [])]} for e in run["executions"]]}
        runner.check("Newman all six actual Staff API assertions", process.returncode == 0 and not run["failures"]
            and run["stats"]["requests"]["total"] == 13 and run["stats"]["assertions"]["total"] >= 35)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--environment", type=Path, required=True)
    parser.add_argument("--ca-file", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--operational-faults", action="store_true")
    parser.add_argument("--provision-revocation-actor", action="store_true")
    parser.add_argument("--newman", action="store_true")
    args = parser.parse_args()
    env = json.loads(args.environment.read_text(encoding="utf-8-sig"))
    values = {v["key"]: v.get("value") for v in env["values"] if v.get("enabled", True)}
    runner = StaffIntegration(values, args.ca_file, args.output)
    try:
        runner.run(args.operational_faults, args.provision_revocation_actor)
        if args.newman: newman(runner, args.ca_file)
        runner.report["dbReadback"] = runner.state()
        runner.report["finishedAt"] = datetime.now(timezone.utc).isoformat()
        runner.save()
    except Exception as error:
        runner.report["failure"] = type(error).__name__;runner.save()
        print("FAIL " + type(error).__name__ + "; see sanitized checks in " + str(args.output))
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
