#!/usr/bin/env python3
"""Create a private Newman environment from an execution request and real scoped Published context."""
import argparse
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import re
import subprocess
import runpy
from uuid import UUID, uuid4


def matches_target_ref(job, source_binding):
    if job["targetKind"] != "PULL_REQUEST":
        return job["targetRef"] == source_binding["targetRef"]
    ref = re.fullmatch(r"refs/pull/([1-9][0-9]*)/head", job["targetRef"])
    return ref is not None and ref[1] == source_binding["targetRef"]


def verified_s03_evidence(payload):
    """Verify job and Published mapping for acceptance. Runtime never reads another service's database."""
    scope = payload["scope"]
    values = {key: str(UUID(scope[key])) for key in ("tenantId", "workspaceId", "repositoryConnectionId")}
    values["job"] = str(UUID(payload["jobId"]))
    sql = """
        BEGIN READ ONLY;
        SELECT json_build_object('attemptId', j.applied_attempt_id, 'status', j.status,
            'headSha', j.authoritative_target_sha, 'targetKind', j.target_kind, 'targetRef', j.target_ref,
            'configRevision', j.config_revision, 'findings', coalesce((
                SELECT json_agg(f.evidence_payload->'witnesses') FROM intelligence.analysis_findings f
                WHERE f.tenant_id=j.tenant_id AND f.job_id=j.job_id
            ), '[]'::json))::text
        FROM intelligence.analysis_jobs j WHERE j.job_id=:'job'::uuid AND j.tenant_id=:'tenantId'::uuid
            AND j.workspace_id=:'workspaceId'::uuid AND j.repository_connection_id=:'repositoryConnectionId'::uuid;
        ROLLBACK;
    """
    result = subprocess.check_output(
        ["docker", "exec", "-i", "livingdocs-postgres-1", "sh", "-c",
         'exec psql -qXAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"', "psql",
         *[part for key, value in values.items() for part in ("-v", f"{key}={value}")]], input=sql, text=True,
    ).strip()
    if not result:
        raise SystemExit("No scoped S03 AnalysisJob. Real-source acceptance cannot start.")
    job = json.loads(result)
    source_binding = payload["sourceBinding"]
    if (job["status"] != "COMPLETED" or job["attemptId"] != payload["attemptId"]
            or any(job[field] != source_binding[field] for field in ("headSha", "targetKind", "configRevision"))
            or not matches_target_ref(job, source_binding)):
        raise SystemExit("Execution does not match the completed S03 job and applied attempt.")
    for candidate in payload["candidates"]:
        required = {(fact["path"], fact[side]["sha"], side.upper())
                    for fact in candidate["sourceFacts"] for side in ("before", "after") if fact.get(side)}
        mapping_found = False
        source_verified = False
        for finding in job["findings"]:
            witnesses = [witness for witness in finding or [] if witness["status"] == "VERIFIED"]
            # S03 emits document and source witnesses separately in the same finding.
            mapping_found_in_finding = any(
                doc.get("documentId") == candidate["documentId"]
                and doc.get("documentVersion") == candidate["documentVersionId"]
                and doc.get("bindingId") == candidate["bindingId"]
                and doc.get("documentBoundSha") == candidate["documentBoundSha"]
                and doc.get("evaluatedTargetSha") == source_binding["headSha"]
                for doc in (witness.get("documentRef") or {} for witness in witnesses)
            )
            if not mapping_found_in_finding:
                continue
            mapping_found = True
            locators = {(item["path"], item["pinnedSha"], item["sideRole"])
                        for witness in witnesses for item in witness.get("sourceLocators", [])
                        if item["repository"] == scope["repositoryConnectionId"] and item["filePresence"] == "PRESENT"}
            if required <= locators:
                source_verified = True
                break
        if not mapping_found:
            raise SystemExit("No S03 evidence maps this candidate to the exact Published version.")
        if not source_verified:
            raise SystemExit("Verified source facts and Published mapping do not appear in the same S03 finding.")



def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--request", type=Path, required=True, help="C3 request JSON produced from scoped S03/C2 evidence")
    parser.add_argument("--s03-secret-file", required=True)
    parser.add_argument("--model-digest", required=True)
    parser.add_argument("--expected-outcome", choices=("ASSESSED", "INCONCLUSIVE"), default="ASSESSED")
    parser.add_argument("--synthetic-smoke", action="store_true",
                        help="Explicit HTTP/provider contract smoke only; requires INCONCLUSIVE")
    parser.add_argument("--require-inference", action="store_true", help="Assert a positive provider timing even for INCONCLUSIVE")
    parser.add_argument("--foreign-published", nargs=2, type=UUID, metavar=("DOCUMENT_ID", "VERSION_ID"),
                        help="Optional valid Published scope for cross-scope denial")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()

    helpers = runpy.run_path(str(Path(__file__).with_name("setup-liv129-context-env.py")))
    payload = json.loads(args.request.read_text())
    scope = payload["scope"]
    for candidate in payload["candidates"]:
        document = UUID(candidate["documentId"])
        version = UUID(candidate["documentVersionId"])
        found = helpers["fixture"](document, version)
        if any(found[key] != scope[key] for key in ("tenantId", "workspaceId", "repositoryConnectionId")):
            parser.error("C3 request targets must be Published within the exact execution scope")
    if args.synthetic_smoke:
        if args.expected_outcome != "INCONCLUSIVE":
            parser.error("Synthetic smoke must expect INCONCLUSIVE and cannot evidence a real source")
    else:
        verified_s03_evidence(payload)
    execution = str(UUID(payload["executionId"]))
    payload["sourceBinding"].setdefault("comparisonSha", None)
    payload["sourceBinding"].setdefault("prBaseSha", None)
    payload["deadlineAt"] = (datetime.now(timezone.utc) + timedelta(seconds=270)).isoformat()
    cancellable = {**payload, "executionId": str(uuid4()),
                   "taskKind": "DOCUMENT_UPDATE_SUGGESTION" if payload["taskKind"] == "SEMANTIC_ASSESSMENT"
                   else "SEMANTIC_ASSESSMENT"}
    values = {
        "s01BaseUrl": "http://127.0.0.1:8081", "s05BaseUrl": "http://127.0.0.1:8000",
        "s03Basic": "Basic " + helpers["credentials"](args.s03_secret_file, "s03"),
        "scope": json.dumps(scope), "executionPayload": json.dumps(payload),
        "cancelPayload": json.dumps(cancellable), "executionId": execution,
        "cancelExecutionId": cancellable["executionId"], "expectedOutcome": args.expected_outcome,
        "requireInference": "true" if args.require_inference else "false",
        "inputEvidenceKind": "SYNTHETIC_CONTRACT_SMOKE" if args.synthetic_smoke else "VERIFIED_S03_JOB",
        "modelDigest": "sha256:" + args.model_digest.removeprefix("sha256:"),
        "idempotencyKey": str(uuid4()), "cancelKey": str(uuid4()),
    }
    if args.foreign_published is not None:
        other = helpers["fixture"](*args.foreign_published)
        other_scope = {key: other[key] for key in ("tenantId", "workspaceId", "repositoryConnectionId")}
        if scope == other_scope:
            parser.error("Cross-scope fixture must represent a different scope")
        values["foreignScope"] = json.dumps(other_scope)
    os.umask(0o077)
    with args.output.open("x", encoding="utf-8") as handle:
        json.dump({"name": "LIV-129 execution private", "_postman_variable_scope": "environment",
                   "values": [{"key": key, "value": value, "type": "secret" if key.endswith("Basic") else "default",
                               "enabled": True} for key, value in values.items()]}, handle)
    print(f"Private environment created: {args.output}")


if __name__ == "__main__":
    main()
