"""Explicit live AI fixtures. Read-only SQL verifies published scope and S03 evidence."""

import argparse
import base64
from datetime import datetime, timedelta, timezone
import getpass
import json
import os
from pathlib import Path
import re
import ssl
import subprocess
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import Request, urlopen
import uuid
from uuid import UUID, uuid4


def postgres_container():
    # SQL below is read-only. Explicitly select a fixture when it has a separate project.
    value = os.getenv("LIVINGDOCS_FIXTURE_POSTGRES", "livingdocs-postgres-1")
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]*", value):
        raise ValueError("Invalid PostgreSQL fixture")
    return value


def credentials(path, workload):
    secret = Path(path).read_bytes().strip()
    if not secret or len(secret) > 1024:
        raise SystemExit(f"Invalid {workload} credential file")
    return base64.b64encode(workload.encode() + b":" + secret).decode()


def fixture(document, version):
    sql = """
        BEGIN READ ONLY;
        SELECT json_build_object('tenantId',d.tenant_id,'workspaceId',c.workspace_id,
            'repositoryConnectionId',d.repository_connection_id,'documentId',d.document_id,
            'documentVersionId',v.document_version_id)::text
        FROM document.documents d
        JOIN document.document_collections c USING (tenant_id,collection_id)
        JOIN document.document_versions v USING (tenant_id,document_id)
        WHERE d.document_id=:'document'::uuid AND v.document_version_id=:'version'::uuid
            AND v.state='PUBLISHED' AND d.repository_connection_id IS NOT NULL;
        ROLLBACK;
    """
    result = subprocess.check_output(
        [
            "docker",
            "exec",
            "-i",
            postgres_container(),
            "sh",
            "-c",
            'exec psql -qXAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"',
            "psql",
            "-v",
            f"document={document}",
            "-v",
            f"version={version}",
        ],
        input=sql,
        timeout=30,
        stderr=subprocess.DEVNULL,
        text=True,
    ).strip()
    if not result:
        raise SystemExit("The requested repo-bound Published document/version was not found")
    return json.loads(result)


def context_index(argv):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--document-id", required=True, type=UUID)
    parser.add_argument("--version-id", required=True, type=UUID)
    parser.add_argument("--s03-secret-file", required=True)
    parser.add_argument("--s05-secret-file", required=True)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--query", default="retry policy and instructions")
    args = parser.parse_args(argv)
    values = fixture(args.document_id, args.version_id)
    values.update(
        {
            "s01BaseUrl": "http://127.0.0.1:8081",
            "s04BaseUrl": "http://127.0.0.1:8084",
            "s05BaseUrl": "http://127.0.0.1:8000",
            "gatewayBaseUrl": "http://127.0.0.1:8080",
            "queryText": json.dumps(args.query),
            "s03Basic": credentials(args.s03_secret_file, "s03"),
            "s05Basic": credentials(args.s05_secret_file, "s05"),
        }
    )
    return values, args.output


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
        [
            "docker",
            "exec",
            "-i",
            postgres_container(),
            "sh",
            "-c",
            'exec psql -qXAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB" "$@"',
            "psql",
            *[part for key, value in values.items() for part in ("-v", f"{key}={value}")],
        ],
        input=sql,
        timeout=30,
        stderr=subprocess.DEVNULL,
        text=True,
    ).strip()
    if not result:
        raise SystemExit("No scoped S03 AnalysisJob. Real-source acceptance cannot start.")
    job = json.loads(result)
    source_binding = payload["sourceBinding"]
    if (
        job["status"] != "COMPLETED"
        or job["attemptId"] != payload["attemptId"]
        or any(job[field] != source_binding[field] for field in ("headSha", "targetKind", "configRevision"))
        or not matches_target_ref(job, source_binding)
    ):
        raise SystemExit("Execution does not match the completed S03 job and applied attempt.")
    for candidate in payload["candidates"]:
        required = {
            (fact["path"], fact[side]["sha"], side.upper())
            for fact in candidate["sourceFacts"]
            for side in ("before", "after")
            if fact.get(side)
        }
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
            locators = {
                (item["path"], item["pinnedSha"], item["sideRole"])
                for witness in witnesses
                for item in witness.get("sourceLocators", [])
                if item["repository"] == scope["repositoryConnectionId"] and item["filePresence"] == "PRESENT"
            }
            if required <= locators:
                source_verified = True
                break
        if not mapping_found:
            raise SystemExit("No S03 evidence maps this candidate to the exact Published version.")
        if not source_verified:
            raise SystemExit(
                "Verified source facts and Published mapping do not appear in the same S03 finding."
            )


def execution(argv):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument(
        "--request", type=Path, required=True, help="C3 request JSON produced from scoped S03/C2 evidence"
    )
    parser.add_argument("--s03-secret-file", required=True)
    parser.add_argument("--model-digest", required=True)
    parser.add_argument("--expected-outcome", choices=("ASSESSED", "INCONCLUSIVE"), default="ASSESSED")
    parser.add_argument(
        "--synthetic-smoke",
        action="store_true",
        help="Explicit HTTP/provider contract smoke only; requires INCONCLUSIVE",
    )
    parser.add_argument(
        "--require-inference",
        action="store_true",
        help="Assert a positive provider timing even for INCONCLUSIVE",
    )
    parser.add_argument(
        "--foreign-published",
        nargs=2,
        type=UUID,
        metavar=("DOCUMENT_ID", "VERSION_ID"),
        help="Optional valid Published scope for cross-scope denial",
    )
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args(argv)

    payload = json.loads(args.request.read_text())
    scope = payload["scope"]
    for candidate in payload["candidates"]:
        document = UUID(candidate["documentId"])
        version = UUID(candidate["documentVersionId"])
        found = fixture(document, version)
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
    cancellable = {
        **payload,
        "executionId": str(uuid4()),
        "taskKind": "DOCUMENT_UPDATE_SUGGESTION"
        if payload["taskKind"] == "SEMANTIC_ASSESSMENT"
        else "SEMANTIC_ASSESSMENT",
    }
    values = {
        "s01BaseUrl": "http://127.0.0.1:8081",
        "s05BaseUrl": "http://127.0.0.1:8000",
        "s03Basic": "Basic " + credentials(args.s03_secret_file, "s03"),
        "scope": json.dumps(scope),
        "executionPayload": json.dumps(payload),
        "cancelPayload": json.dumps(cancellable),
        "executionId": execution,
        "cancelExecutionId": cancellable["executionId"],
        "expectedOutcome": args.expected_outcome,
        "requireInference": "true" if args.require_inference else "false",
        "inputEvidenceKind": "SYNTHETIC_CONTRACT_SMOKE" if args.synthetic_smoke else "VERIFIED_S03_JOB",
        "modelDigest": "sha256:" + args.model_digest.removeprefix("sha256:"),
        "idempotencyKey": str(uuid4()),
        "cancelKey": str(uuid4()),
    }
    if args.foreign_published is not None:
        other = fixture(*args.foreign_published)
        other_scope = {key: other[key] for key in ("tenantId", "workspaceId", "repositoryConnectionId")}
        if scope == other_scope:
            parser.error("Cross-scope fixture must represent a different scope")
        values["foreignScope"] = json.dumps(other_scope)
    return values, args.output


def require_url(url):
    value = urlsplit(url)
    if (
        not value.hostname
        or value.username
        or value.password
        or value.query
        or value.fragment
        or value.scheme not in ("http", "https")
        or value.hostname not in ("localhost", "127.0.0.1", "::1")
    ):
        raise SystemExit("Use loopback HTTP(S) for the local acceptance fixture.")


def login(base, path, body, auth=None, ca=None):
    headers = {"Content-Type": "application/json", "Accept": "application/json"}
    if auth:
        headers["Authorization"] = auth
    request = Request(base.rstrip("/") + path, json.dumps(body).encode(), headers, method="POST")
    try:
        with urlopen(request, timeout=15, context=ssl.create_default_context(cafile=ca)) as reply:
            return json.load(reply)["data"]["accessToken"]
    except HTTPError as error:
        correlation = error.headers.get("X-Correlation-ID")
        raise SystemExit(f"{path}: HTTP {error.code} correlation={correlation}") from None
    except URLError:
        raise SystemExit(f"{path}: dependency unavailable") from None


def controlled_draft(argv):
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--gateway", default="http://127.0.0.1:8080")
    parser.add_argument("--s01", default="http://127.0.0.1:8081")
    parser.add_argument("--s04", default="http://127.0.0.1:8084")
    parser.add_argument("--ca")
    parser.add_argument("--s03-secret", required=True, type=Path)
    parser.add_argument("--tenant", required=True, type=uuid.UUID)
    parser.add_argument("--workspace", required=True, type=uuid.UUID)
    parser.add_argument("--repository", required=True, type=uuid.UUID)
    parser.add_argument(
        "--actor-file", type=Path, help="Private acceptance fixture. Default requests login interactively."
    )
    parser.add_argument(
        "--actor", default="member", help="Actor key in the private fixture with ANALYSIS_READ."
    )
    parser.add_argument("--job", type=uuid.UUID)
    parser.add_argument("--head")
    parser.add_argument("--workflow-state", choices=["PREVIEW", "DRAFT_CREATED"])
    parser.add_argument("--draft", type=uuid.UUID)
    args = parser.parse_args(argv)
    for base in (args.gateway, args.s01, args.s04):
        require_url(base)
    if args.workflow_state and not (
        args.job and args.head and (args.draft or args.workflow_state == "PREVIEW")
    ):
        parser.error(
            "Real positive readback requires the job, Git head and exact Draft ID for the official case."
        )

    if args.actor_file:
        actor = json.loads(args.actor_file.read_text())["actors"][args.actor]["credentials"]
        credentials = {"email": actor["email"], "password": actor["password"]}
    else:
        credentials = {
            "email": input("Actor email: ").strip(),
            "password": getpass.getpass("Actor password: "),
        }
    user_token = login(args.gateway, "/api/v1/auth/login", credentials, ca=args.ca)
    operation_id = str(uuid.uuid4())
    basic = base64.b64encode(("s03:" + args.s03_secret.read_text().strip()).encode()).decode()
    workload_token = login(
        args.s01,
        "/internal/v1/auth/service-tokens",
        {
            "audience": "livingdocs-s04-internal",
            "operation": "document-candidate:read",
            "method": "GET",
            "path": f"/internal/v1/document-candidates/{operation_id}",
            "tenantId": str(args.tenant),
            "workspaceId": str(args.workspace),
            "repositoryConnectionId": str(args.repository),
        },
        "Basic " + basic,
        ca=args.ca,
    )
    values = {
        "gatewayBase": args.gateway.rstrip("/"),
        "s04Base": args.s04.rstrip("/"),
        "workloadToken": workload_token,
        "operationId": operation_id,
        "userToken": user_token,
        "jobId": str(args.job or ""),
        "headSha": args.head or "",
        "workflowState": args.workflow_state or "",
        "draftVersionId": str(args.draft or ""),
    }
    return values, None
