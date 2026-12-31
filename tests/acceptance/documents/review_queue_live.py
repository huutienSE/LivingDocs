"""LIV-144: exercise API-115 with real login, authoring, Submit and Staff decisions.

Accepts a private Postman environment; never provisions roles/grants or writes SQL.
Creates two isolated documents through API-100/105. Existing collection and access
must already be valid. Decision PASS is optional and may use a separately identified
API-120 runtime sharing the same canonical DB. No automatic dependency restarts.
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


class LiveQueue:
    def __init__(self, values, ca_file, output):
        self.v, self.output = values, output
        self.ssl = ssl.create_default_context(cafile=str(ca_file))
        self.report = {"startedAt": datetime.now(timezone.utc).isoformat(),
                       "scope": "LIV-144 API-115 real services; no SQL authority or candidate fixtures",
                       "checks": [], "resources": [], "externalFindings": [],
                       "limits": ["No FE, load/SLA, live severity producer or grant revocation test."]}
        self.run_id = "liv144-" + uuid4().hex

    def save(self):
        self.output.parent.mkdir(parents=True, exist_ok=True)
        self.output.write_text(json.dumps(self.report, indent=2) + "\n", encoding="utf-8")

    def check(self, name, condition):
        self.report["checks"].append({"name": name, "result": "PASS" if condition else "FAIL"})
        self.save()
        if not condition:
            raise AssertionError(name)
        print("PASS " + name, flush=True)

    def request(self, base, path, token=None, body=None, headers=None, method=None):
        parsed = urlsplit(base)
        if parsed.scheme != "https" and not (parsed.scheme == "http" and parsed.hostname in ("127.0.0.1", "localhost")):
            raise ValueError("HTTPS is required except loopback Gateway HTTP")
        h = {"Accept": "application/json", "X-Correlation-ID": self.run_id}
        if token:
            h["Authorization"] = "Bearer " + token
        if body is not None:
            h["Content-Type"] = "application/json"
        h.update(headers or {})
        req = Request(base.rstrip("/") + path, data=None if body is None else json.dumps(body).encode(),
                      headers=h, method=method)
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

    def queue(self, token, params=None):
        suffix = "?" + urlencode(params) if params else ""
        return self.request(self.v["gatewayUrl"], "/api/v1/review-queue" + suffix, token)

    def items(self):
        # Fail rather than silently truncate a larger environment's result.
        items = []
        for page in range(int(self.v.get("maxQueuePages", 20))):
            status, body, headers = self.queue(self.staff, {"workspaceId": self.v["workspaceId"],
                "repositoryConnectionId": self.v["repositoryConnectionId"], "page": page, "size": 100})
            self.check("scoped queue page " + str(page), status == 200 and body.get("code") == "REVIEW_QUEUE_LOADED"
                       and headers.get("cache-control") == "no-store" and headers.get("x-correlation-id") == self.run_id)
            data = body["data"]
            items.extend(data["items"])
            if len(items) == data["totalElements"]:
                self.check("queue count and canonical scope", len({x["versionId"] for x in items}) == len(items)
                    and all(x["workspaceId"] == self.v["workspaceId"]
                            and x["repositoryConnectionId"] == self.v["repositoryConnectionId"]
                            and x["state"] == "IN_REVIEW" and x["reviewStage"] == "STAFF_REVIEW" for x in items))
                return {x["versionId"]: x for x in items}
        raise AssertionError("Queue pagination exceeded configured execution budget")

    def mutation(self, path, token, body, status, key, revision=None, base=None):
        headers = {"Idempotency-Key": key}
        if revision is not None:
            version = path.split("/")[4]
            headers["If-Match"] = f'"{version}:revision-{revision}"'
        code, result, _ = self.request(base or self.v["gatewayUrl"], path, token, body, headers)
        self.report.setdefault("mutations", []).append({"operation": path.rsplit("/", 1)[-1],
            "status": code, "code": result.get("code"), "key": key})
        self.check(path.rsplit("/", 1)[-1] + " HTTP " + str(status), code == status)
        return result["data"]

    def state(self):
        # Read-only DB evidence for these API-created resources, using existing
        # container operator configuration without printing passwords or JWTs.
        container = self.v["postgresContainer"]
        inspected = json.loads(subprocess.check_output(["docker", "inspect", container]))[0]
        env = dict(x.split("=", 1) for x in inspected["Config"]["Env"] if "=" in x)
        ids = ",".join("'" + x["versionId"] + "'" for x in self.report["resources"])
        query = f"""BEGIN READ ONLY;
SELECT coalesce(json_agg(x ORDER BY version_id), '[]'::json) FROM (
 SELECT v.document_version_id AS version_id, v.state, v.review_stage, v.revision,
 (SELECT count(*) FROM document.submit_requests s WHERE s.document_version_id=v.document_version_id) AS submissions,
 (SELECT count(*) FROM document.review_decisions d WHERE d.document_version_id=v.document_version_id) AS decisions,
 (SELECT count(*) FROM document.document_audits a WHERE a.document_id=v.document_id) AS audits,
 (SELECT count(*) FROM document.content_revisions c WHERE c.document_version_id=v.document_version_id) AS content_revisions
 FROM document.document_versions v WHERE v.document_version_id IN ({ids})
) x;
COMMIT;"""
        result = subprocess.run(["docker", "exec", "-i", container, "psql", "-X", "-qAt", "-v", "ON_ERROR_STOP=1",
            "-U", env["POSTGRES_USER"], "-d", env.get("POSTGRES_DB", "livingdocs")],
            input=query.encode(), capture_output=True, timeout=20)
        if result.returncode:
            raise RuntimeError("Read-only DB evidence failed; raw diagnostics suppressed")
        return json.loads(result.stdout)

    def run(self):
        self.staff, self.developer = self.login("staff"), self.login("developer")
        status, context, _ = self.request(self.v["s01Base"], "/api/v1/users/me/access-context", self.staff)
        self.check("real API-038 Staff context", status == 200 and bool(context.get("data")))
        self.report["authority"] = {"staffIdentity": context["data"].get("identityId"),
            "tenantId": self.v["tenantId"], "workspaceId": self.v["workspaceId"],
            "repositoryConnectionId": self.v["repositoryConnectionId"]}
        for index in range(2):
            doc = self.mutation("/api/v1/workspaces/" + self.v["workspaceId"] + "/documents", self.developer,
                {"title": self.run_id + "-" + str(index), "collectionId": self.v["collectionId"],
                 "repositoryConnectionId": self.v["repositoryConnectionId"]}, 201, self.run_id + f"-create-{index}")
            draft = self.mutation("/api/v1/documents/" + doc["documentId"] + "/versions", self.developer,
                {"content": "# LIV-144 queue integration\n\nIsolated real API-created candidate.",
                 "contentFormat": "MARKDOWN", "targetKind": "TRACKED_BRANCH", "targetRef": self.v["targetRef"],
                 "sourceRelationship": "CODE_RELATED"}, 201, self.run_id + f"-draft-{index}")
            self.report["resources"].append(draft)
            self.save()
        ids = [x["versionId"] for x in self.report["resources"]]
        self.check("Drafts absent from Staff queue", not set(ids).intersection(self.items()))
        for index, draft in enumerate(self.report["resources"]):
            self.mutation("/api/v1/document-versions/" + draft["versionId"] + "/submit", self.developer,
                          {"note": "LIV-144 queue verification"}, 200, self.run_id + f"-submit-{index}", draft["revision"])
        items = self.items()
        self.check("Submit appears with source and real submission attribution", all(
            version in items and items[version]["sourceSha"] == draft["sourceSha"]
            and items[version]["submittedAt"] and items[version]["submittedBy"]
            and items[version].get("driftSeverity") is None
            for version, draft in zip(ids, self.report["resources"])))
        first_submission = items[ids[0]]["submittedAt"]
        before = self.state()
        self.read_checks(ids)
        self.check("GET and denied reads do not mutate versions/receipts/decisions/audits/content", before == self.state())
        version = ids[0]
        path = "/api/v1/document-versions/" + version
        self.mutation(path + "/staff-decisions", self.staff,
            {"decision": "RETURN_FOR_REVISION", "feedback": "LIV-144 queue lifecycle check", "evidenceRefs": []},
            200, self.run_id + "-return", 1)
        self.check("Return removes candidate from queue", version not in self.items())
        self.mutation(path + "/submit", self.developer, {"note": "LIV-144 resubmit"}, 200, self.run_id + "-resubmit", 2)
        items = self.items()
        self.check("Resubmit reappears using latest submission", version in items and items[version]["submittedAt"] > first_submission)
        if self.v.get("passDecisionBase"):
            version = ids[1]
            status, evidence, _ = self.request(self.v["gatewayUrl"], "/api/v1/document-versions/" + version + "/evidence", self.staff)
            self.check("real API-105 evidence available for PASS", status == 200 and bool(evidence.get("data", {}).get("evidence")))
            refs = [e["ref"] for e in evidence["data"]["evidence"]]
            self.mutation("/api/v1/document-versions/" + version + "/staff-decisions", self.staff,
                {"decision": "PASS", "feedback": "LIV-144 queue integration", "evidenceRefs": refs},
                200, self.run_id + "-pass", 1, self.v["passDecisionBase"])
            self.check("real PASS removes candidate from API-115 queue", version not in self.items())
            self.report["passRuntime"] = self.v.get("passRuntimeRevision", "UNSPECIFIED")
        else:
            self.report["limits"].append("Live PASS-to-queue not run: API-120 source adapter runtime not supplied.")
        self.report["dbReadback"] = self.state()
        self.report["completedAt"] = datetime.now(timezone.utc).isoformat()
        self.save()
        return ids[0]

    def read_checks(self, ids):
        for sort in ("REPOSITORY", "TEMPLATE", "DRIFT_SEVERITY", "SUBMISSION_DATE"):
            for direction in ("ASC", "DESC"):
                query = {"workspaceId": self.v["workspaceId"], "repositoryConnectionId": self.v["repositoryConnectionId"],
                         "sort": sort, "direction": direction, "size": 100}
                s, b, _ = self.queue(self.staff, query)
                s2, b2, _ = self.queue(self.staff, query)
                self.check(sort + " " + direction + " stable repeated read", s == s2 == 200 and b["data"] == b2["data"])
        s, b, _ = self.queue(self.staff, {"size": 1})
        s2, b2, _ = self.queue(self.staff, {"size": 1, "page": 1})
        self.check("pagination count and distinct candidates", s == s2 == 200 and b["data"]["totalElements"] == b2["data"]["totalElements"]
                   and len(b["data"]["items"]) == len(b2["data"]["items"]) == 1
                   and b["data"]["items"][0]["versionId"] != b2["data"]["items"][0]["versionId"])
        for name, params in [("unknown template", {"templateId": str(uuid4())}),
                              ("unknown HIGH severity", {"driftSeverity": "HIGH", "submittedFrom": self.report["startedAt"]}),
                              ("future submissions", {"submittedFrom": "2099-01-01T00:00:00Z"}),
                              ("page beyond result", {"page": 1000000})]:
            status, body, _ = self.queue(self.staff, params)
            self.check(name + " empty page", status == 200 and body["data"]["items"] == [])
        for query in ("size=0", "size=101", "page=-1", "sort=title", "direction=down", "workspaceId=bad",
                      "submittedFrom=bad", "submittedFrom=2099-01-01T00%3A00%3A00Z&submittedTo=2000-01-01T00%3A00%3A00Z",
                      "foo=bar", "size=1&size=2", "templateId=", "size=2&page=2147483647"):
            s, b, h = self.request(self.v["gatewayUrl"], "/api/v1/review-queue?" + query, self.staff)
            self.check("reject query " + query, s == 400 and b.get("code") and b.get("correlationId") == self.run_id
                       and "application/problem+json" in h.get("content-type", ""))
        for parameter in ("workspaceId", "repositoryConnectionId"):
            s, b, _ = self.queue(self.staff, {parameter: str(uuid4())})
            self.check("deny ungranted " + parameter, s == 403 and b.get("code") == "REVIEW_FORBIDDEN")
        s, b, _ = self.queue(self.developer)
        self.check("Developer cannot read Staff queue", s == 403 and b.get("code") == "REVIEW_FORBIDDEN")
        for prefix in ("noTenant", "deniedStaff"):
            if self.v.get(prefix + "Email"):
                s, b, _ = self.queue(self.login(prefix))
                self.check(prefix + " denied without data leak", s == 403 and "data" not in b)
        for token in (None, "invalid.jwt.signature"):
            for base in (self.v["directS04Url"], self.v["gatewayUrl"]):
                s, b, h = self.request(base, "/api/v1/review-queue", token)
                self.check(("anonymous" if token is None else "invalid JWT") + " denied at " + base, s == 401)
                conforms = b.get("status") == 401 and bool(b.get("code")) and bool(b.get("correlationId"))
                if base == self.v["directS04Url"]:
                    self.check("direct S04 authentication Problem", conforms and "application/problem+json" in h.get("content-type", ""))
                elif not conforms:
                    self.report["externalFindings"].append("Gateway 401 denies access but lacks RFC9457 Problem body")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--environment", required=True, type=Path)
    parser.add_argument("--ca-file", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--newman", action="store_true")
    args = parser.parse_args()
    private = json.loads(args.environment.read_text(encoding="utf-8-sig"))
    values = {v["key"]: v.get("value") for v in private["values"] if v.get("enabled", True)}
    required = ("s01Base", "gatewayUrl", "directS04Url", "staffEmail", "staffPassword", "developerEmail", "developerPassword",
                "tenantId", "workspaceId", "repositoryConnectionId", "collectionId", "targetRef", "postgresContainer")
    if any(not values.get(k) for k in required):
        parser.error("Missing private environment values; see required keys in runner.")
    runner = LiveQueue(values, args.ca_file, args.output)
    try:
        version = runner.run()
        if args.newman:
            run_newman(runner, version, args.ca_file)
    except Exception as error:
        runner.report["failure"] = type(error).__name__
        runner.save()
        print("FAIL " + type(error).__name__ + "; inspect sanitized checks in " + str(args.output))
        return 1
    return 0


def run_newman(runner, version, ca_file):
    npx = shutil.which("npx.cmd") or shutil.which("npx")
    if not npx:
        raise RuntimeError("Node/npm npx is required")
    with tempfile.TemporaryDirectory(prefix="liv144-newman-") as directory:
        directory = Path(directory)
        environment = directory / "private.json"
        report = directory / "raw.json"
        values = {"gatewayUrl": runner.v["gatewayUrl"], "accessToken": runner.staff,
                  "workspaceId": runner.v["workspaceId"], "repositoryConnectionId": runner.v["repositoryConnectionId"],
                  "versionId": version, "unknownTemplateId": str(uuid4())}
        environment.write_text(json.dumps({"values": [{"key": k, "value": v, "enabled": True} for k, v in values.items()]}), encoding="utf-8")
        collection = suite_file("review", "Live queue")
        result = subprocess.run([npx, "--yes", "newman@6.2.3", "run", str(collection), "--environment", str(environment),
            "--ssl-extra-ca-certs", str(ca_file.resolve()), "--timeout-request", "40000", "--timeout", "240000",
            "--reporters", "json", "--reporter-json-export", str(report)], capture_output=True, timeout=260)
        if not report.exists():
            raise RuntimeError("Newman did not produce a report; raw diagnostics suppressed")
        run = json.loads(report.read_text(encoding="utf-8-sig"))["run"]
        runner.report["newman"] = {"exitCode": result.returncode, "stats": run["stats"], "failureCount": len(run["failures"]),
            "checks": [{"name": e["item"]["name"], "status": e.get("response", {}).get("code"),
                "assertions": [{"name": a["assertion"], "passed": not a.get("error")} for a in e.get("assertions", [])]}
                for e in run["executions"]], "collectionSha256": hashlib.sha256(collection.read_bytes()).hexdigest()}
        runner.check("Newman real queue assertions", result.returncode == 0 and not run["failures"]
                     and run["stats"]["requests"]["total"] == 10 and run["stats"]["assertions"]["total"] >= 20)


if __name__ == "__main__":
    raise SystemExit(main())
