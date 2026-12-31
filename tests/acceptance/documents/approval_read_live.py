"""LIV-98: exercise API-122/123 on a prepared real environment, no SQL fixtures.

Real logins (Manager, Staff, Developer), real API-038, documents created through API-100/105,
Submit (API-119) and Staff PASS (API-120) put versions at MANAGER_APPROVAL; then the Manager
reads them through API-122/123. Accepts a private Postman environment; never provisions roles or
grants and never writes SQL. The optional postgresContainer is used only for READ ONLY evidence.
Staff PASS may use a separately identified API-120 runtime (passDecisionBase) sharing the same DB.
"""
import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import shutil
import ssl
import subprocess
import tempfile
from urllib.error import HTTPError
from urllib.parse import urlencode, urlsplit
from urllib.request import Request, urlopen
from uuid import uuid4

import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from postman.run import suite_file

ROOT = Path(__file__).resolve().parents[3]
REQUIRED = ("s01Base", "gatewayUrl", "directS04Url", "managerEmail", "managerPassword", "staffEmail", "staffPassword",
            "developerEmail", "developerPassword", "tenantId", "workspaceId", "repositoryConnectionId", "collectionId",
            "targetRef")


class LiveApproval:
    def __init__(self, values, ca_file, output):
        self.v, self.output = values, output
        self.ssl = ssl.create_default_context(cafile=str(ca_file)) if ca_file else ssl.create_default_context()
        self.run_id = "liv98-" + uuid4().hex
        self.report = {"startedAt": datetime.now(timezone.utc).isoformat(),
                       "scope": "LIV-98 API-122/123 on real services; no SQL authority or version fixtures",
                       "checks": [], "resources": [], "externalFindings": [],
                       "limits": ["No FE, load/SLA, grant revocation or dependency outage in this live run "
                                  "(those run in tests/acceptance/documents/approval_read_integration.py)."]}

    def save(self):
        self.output.parent.mkdir(parents=True, exist_ok=True)
        self.output.write_text(json.dumps(self.report, indent=2) + "\n", encoding="utf-8")

    def check(self, name, condition):
        self.report["checks"].append({"name": name, "result": "PASS" if condition else "FAIL"})
        self.save()
        if not condition:
            raise AssertionError(name)
        print("PASS " + name, flush=True)

    def request(self, base, path, token=None, body=None, headers=None):
        parsed = urlsplit(base)
        if parsed.scheme != "https" and not (parsed.scheme == "http" and parsed.hostname in ("127.0.0.1", "localhost")):
            raise ValueError("HTTPS is required except loopback HTTP")
        h = {"Accept": "application/json", "X-Correlation-ID": self.run_id}
        if token:
            h["Authorization"] = "Bearer " + token
        if body is not None:
            h["Content-Type"] = "application/json"
        h.update(headers or {})
        req = Request(base.rstrip("/") + path, data=None if body is None else json.dumps(body).encode(), headers=h)
        try:
            response = urlopen(req, context=self.ssl, timeout=40)
        except HTTPError as error:
            response = error
        with response:
            raw = response.read()
            try:
                data = json.loads(raw) if raw else {}
            except ValueError:
                data = {}
            return response.status, data, {k.lower(): v for k, v in response.headers.items()}

    def login(self, prefix):
        status, body, _ = self.request(self.v["s01Base"], "/api/v1/auth/login", body={
            "email": self.v[prefix + "Email"], "password": self.v[prefix + "Password"]})
        self.check(prefix + " real S01 login", status == 200 and bool(body.get("data", {}).get("accessToken")))
        return body["data"]["accessToken"]

    def mutation(self, path, token, body, status, key, revision=None, base=None):
        headers = {"Idempotency-Key": key}
        if revision is not None:
            headers["If-Match"] = f'"{path.split("/")[4]}:revision-{revision}"'
        code, result, _ = self.request(base or self.v["gatewayUrl"], path, token, body, headers)
        self.report.setdefault("mutations", []).append({"operation": path.rsplit("/", 1)[-1], "status": code,
                                                        "code": result.get("code"), "key": key})
        self.check(path.rsplit("/", 1)[-1] + " HTTP " + str(status), code == status)
        return result["data"]

    def queue(self, token, params=None, base=None):
        suffix = "?" + urlencode(params) if params else ""
        return self.request(base or self.v["gatewayUrl"], "/api/v1/approval-queue" + suffix, token)

    def context(self, token, version, base=None):
        return self.request(base or self.v["gatewayUrl"], "/api/v1/document-versions/" + version + "/approval-context", token)

    def queue_ids(self):
        status, body, _ = self.queue(self.manager, {"size": 100})
        self.check("Manager queue readable", status == 200 and body.get("code") == "APPROVAL_QUEUE_LOADED")
        if body["data"]["totalElements"] > 100:
            raise AssertionError("Queue larger than one page; use an isolated workspace")
        return [item["versionId"] for item in body["data"]["items"]]

    def state(self):
        """READ ONLY database evidence for the API-created versions (optional)."""
        container = self.v.get("postgresContainer")
        if not container:
            return None
        inspected = json.loads(subprocess.check_output(["docker", "inspect", container]))[0]
        env = dict(x.split("=", 1) for x in inspected["Config"]["Env"] if "=" in x)
        ids = ",".join("'" + x["versionId"] + "'" for x in self.report["resources"])
        query = f"""BEGIN READ ONLY;
SELECT coalesce(json_agg(x ORDER BY version_id), '[]'::json) FROM (
 SELECT v.document_version_id AS version_id, v.state, v.review_stage, v.revision,
 (SELECT count(*) FROM document.review_decisions d WHERE d.document_version_id=v.document_version_id) AS staff_decisions,
 (SELECT count(*) FROM document.approval_decisions a WHERE a.document_version_id=v.document_version_id) AS approval_decisions,
 (SELECT count(*) FROM document.document_audits a WHERE a.document_id=v.document_id) AS audits
 FROM document.document_versions v WHERE v.document_version_id IN ({ids})) x;
COMMIT;"""
        result = subprocess.run(["docker", "exec", "-i", container, "psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1",
                                 "-U", env["POSTGRES_USER"], "-d", env.get("POSTGRES_DB", "livingdocs")],
                                input=query.encode(), capture_output=True, timeout=20)
        if result.returncode:
            raise RuntimeError("Read-only DB evidence failed; raw diagnostics suppressed")
        return json.loads(result.stdout)

    def create_submitted(self, index):
        doc = self.mutation("/api/v1/workspaces/" + self.v["workspaceId"] + "/documents", self.developer,
                            {"title": f"{self.run_id}-{index}", "collectionId": self.v["collectionId"],
                             "repositoryConnectionId": self.v["repositoryConnectionId"]}, 201, f"{self.run_id}-create-{index}")
        draft = self.mutation("/api/v1/documents/" + doc["documentId"] + "/versions", self.developer,
                              {"content": "# LIV-98 approval read\n\nReal API-created candidate.", "contentFormat": "MARKDOWN",
                               "targetKind": "TRACKED_BRANCH", "targetRef": self.v["targetRef"],
                               "sourceRelationship": "CODE_RELATED"}, 201, f"{self.run_id}-draft-{index}")
        self.mutation("/api/v1/document-versions/" + draft["versionId"] + "/submit", self.developer,
                      {"note": "LIV-98 approval read"}, 200, f"{self.run_id}-submit-{index}", draft["revision"])
        self.report["resources"].append(draft)
        self.save()
        return draft

    def staff_pass(self, draft, index):
        version = draft["versionId"]
        status, evidence, _ = self.request(self.v["gatewayUrl"], "/api/v1/document-versions/" + version + "/evidence", self.staff)
        self.check(f"real evidence available for PASS ({index})", status == 200 and bool(evidence.get("data", {}).get("evidence")))
        refs = [e["ref"] for e in evidence["data"]["evidence"]]
        self.mutation("/api/v1/document-versions/" + version + "/staff-decisions", self.staff,
                      {"decision": "PASS", "feedback": "LIV-98 approval read", "evidenceRefs": refs}, 200,
                      f"{self.run_id}-pass-{index}", draft["revision"] + 1, self.v.get("passDecisionBase"))

    def run(self):
        self.manager, self.staff, self.developer = self.login("manager"), self.login("staff"), self.login("developer")
        status, context, _ = self.request(self.v["s01Base"], "/api/v1/users/me/access-context", self.manager)
        grant = next((g for g in context.get("data", {}).get("workspaceGrants", []) if g["workspaceId"] == self.v["workspaceId"]), {})
        self.check("real API-038 Manager grant with effective repository",
                   status == 200 and "DOCUMENT_FINAL_APPROVE" in grant.get("permissions", [])
                   and self.v["repositoryConnectionId"] in grant.get("repositoryIds", []))
        self.report["authority"] = {"managerIdentity": context["data"].get("identityId"), "tenantId": self.v["tenantId"],
                                    "workspaceId": self.v["workspaceId"], "repositoryConnectionId": self.v["repositoryConnectionId"]}
        first, second, waiting = (self.create_submitted(i) for i in range(3))
        ids = [first["versionId"], second["versionId"], waiting["versionId"]]
        self.check("Submitted (Staff Review) versions are not in the Manager queue", not set(ids).intersection(self.queue_ids()))
        self.staff_pass(first, 0)
        self.staff_pass(second, 1)
        queue = self.queue_ids()
        self.check("Both PASS versions appear, first PASS before second",
                   first["versionId"] in queue and second["versionId"] in queue
                   and queue.index(first["versionId"]) < queue.index(second["versionId"]))
        self.check("Version still at Staff Review stays out of the queue", waiting["versionId"] not in queue)
        before = self.state()
        self.read_checks(first, waiting)
        self.check("API-122/123 reads and denials do not mutate state", before == self.state())
        self.report["dbReadback"] = self.state()
        self.report["completedAt"] = datetime.now(timezone.utc).isoformat()
        self.save()
        return first["versionId"], waiting["versionId"]

    def read_checks(self, passed, waiting):
        version = passed["versionId"]
        status, body, headers = self.context(self.manager, version)
        data = body.get("data", {})
        self.check("API-123 context for a real PASS version", status == 200 and body.get("code") == "APPROVAL_CONTEXT_LOADED"
                   and data.get("awaitingManagerDecision") is True and data["version"]["reviewStage"] == "MANAGER_APPROVAL")
        self.check("API-123 ETag bound to the live revision",
                   headers.get("etag") == f'"{version}:revision-{data["version"]["revision"]}"' and "no-store" in headers.get("cache-control", ""))
        self.check("API-123 shows the real Staff PASS, content and evidence",
                   any(d["decision"] == "PASS" for d in data["staffDecisions"]) and data.get("currentContent") is not None
                   and len(data["evidence"]) > 0
                   and data["version"]["sourceBinding"]["repositoryConnectionId"] == self.v["repositoryConnectionId"])
        status, body, _ = self.context(self.manager, waiting["versionId"])
        self.check("API-123 Staff Review version readable but not awaiting", status == 200 and body["data"]["awaitingManagerDecision"] is False)
        s1, b1, _ = self.queue(self.manager, {"size": 1})
        s2, b2, _ = self.queue(self.manager, {"size": 1, "page": 1})
        self.check("API-122 pagination: same total, distinct items", s1 == s2 == 200
                   and b1["data"]["totalElements"] == b2["data"]["totalElements"] >= 2
                   and b1["data"]["items"][0]["versionId"] != b2["data"]["items"][0]["versionId"])
        status, body, _ = self.queue(self.manager, {"page": 1000000})
        self.check("API-122 page beyond result is empty", status == 200 and body["data"]["items"] == [])
        for query in ("size=0", "size=101", "page=-1", "page=abc"):
            s, b, h = self.request(self.v["gatewayUrl"], "/api/v1/approval-queue?" + query, self.manager)
            self.check("API-122 reject " + query, s == 400 and b.get("code") == "INVALID_REQUEST"
                       and b.get("correlationId") == self.run_id and "application/problem+json" in h.get("content-type", ""))
        s, b, _ = self.context(self.manager, str(uuid4()))
        self.check("API-123 unknown version 404", s == 404 and b.get("code") == "DOCUMENT_VERSION_NOT_FOUND")
        s, b, _ = self.request(self.v["gatewayUrl"], "/api/v1/document-versions/not-a-uuid/approval-context", self.manager)
        self.check("API-123 malformed id 400", s == 400 and b.get("code") == "INVALID_REQUEST")
        for name, token in (("Staff", self.staff), ("Developer", self.developer)):
            s, b, _ = self.queue(token)
            s2, b2, _ = self.context(token, version)
            self.check(name + " without MANAGER denied on both reads",
                       s == s2 == 403 and b.get("code") == b2.get("code") == "APPROVAL_FORBIDDEN" and "data" not in b2)
        for token in (None, "invalid.jwt.signature"):
            for base in (self.v["directS04Url"], self.v["gatewayUrl"]):
                s, b, h = self.queue(token, base=base)
                self.check(("anonymous" if token is None else "invalid JWT") + " denied at " + base, s == 401)
                conforms = b.get("status") == 401 and bool(b.get("code")) and bool(b.get("correlationId"))
                if base == self.v["directS04Url"]:
                    self.check("direct S04 authentication Problem", conforms and "application/problem+json" in h.get("content-type", ""))
                elif not conforms:
                    self.report["externalFindings"].append("Gateway 401 denies access but lacks RFC9457 Problem body")


def run_newman(runner, version, waiting, ca_file):
    collection_path = suite_file("approval", "Manager live")
    npx = shutil.which("npx.cmd") or shutil.which("npx")
    if not npx:
        raise RuntimeError("Node/npm npx is required")
    with tempfile.TemporaryDirectory(prefix="liv98-newman-") as directory:
        directory = Path(directory)
        environment, raw = directory / "private.json", directory / "raw.json"
        values = {"gatewayUrl": runner.v["gatewayUrl"], "managerToken": runner.manager, "staffToken": runner.staff,
                  "workspaceId": runner.v["workspaceId"], "repositoryConnectionId": runner.v["repositoryConnectionId"],
                  "versionId": version, "waitingVersionId": waiting, "unknownVersionId": str(uuid4())}
        environment.write_text(json.dumps({"values": [{"key": k, "value": v, "enabled": True} for k, v in values.items()]}),
                               encoding="utf-8")
        command = [npx, "--yes", "newman@6.2.3", "run", str(collection_path), "--environment", str(environment),
                   "--timeout-request", "40000", "--timeout", "240000", "--reporters", "json", "--reporter-json-export", str(raw)]
        if ca_file:
            command[5:5] = ["--ssl-extra-ca-certs", str(ca_file.resolve())]
        result = subprocess.run(command, capture_output=True, timeout=260)
        if not raw.exists():
            raise RuntimeError("Newman did not produce a report; raw diagnostics suppressed")
        run = json.loads(raw.read_text(encoding="utf-8-sig"))["run"]
        expected = len(json.loads(collection_path.read_text(encoding="utf-8"))["item"])
        runner.report["newman"] = {"exitCode": result.returncode, "stats": run["stats"], "failureCount": len(run["failures"]),
            "checks": [{"name": e["item"]["name"], "status": e.get("response", {}).get("code"),
                        "assertions": [{"name": a["assertion"], "passed": not a.get("error")} for a in e.get("assertions", [])]}
                       for e in run["executions"]],
            "collectionSha256": hashlib.sha256(collection_path.read_bytes()).hexdigest()}
        runner.check("Newman real approval-read assertions", result.returncode == 0 and not run["failures"]
                     and run["stats"]["requests"]["total"] == expected and run["stats"]["assertions"]["total"] >= 2 * expected)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--environment", required=True, type=Path, help="Private Postman environment (outside Git)")
    parser.add_argument("--ca-file", type=Path, help="Trusted CA for HTTPS endpoints (optional for loopback HTTP)")
    parser.add_argument("--output", type=Path, default=ROOT / "backend/document-governance-service/target/liv98-live.json")
    parser.add_argument("--newman", action="store_true")
    args = parser.parse_args()
    private = json.loads(args.environment.read_text(encoding="utf-8-sig"))
    values = {v["key"]: v.get("value") for v in private["values"] if v.get("enabled", True)}
    missing = [key for key in REQUIRED if not values.get(key)]
    if missing:
        parser.error("Missing private environment values: " + ", ".join(missing))
    runner = LiveApproval(values, args.ca_file, args.output.resolve())
    try:
        version, waiting = runner.run()
        if args.newman:
            run_newman(runner, version, waiting, args.ca_file)
    except Exception as error:
        runner.report["failure"] = type(error).__name__
        runner.save()
        print("FAIL " + type(error).__name__ + ": " + str(error)[:200] + "; inspect sanitized checks in " + str(args.output))
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
