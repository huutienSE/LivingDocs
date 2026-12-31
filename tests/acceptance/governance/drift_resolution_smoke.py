#!/usr/bin/env python3
"""Multi-actor LIV-132 governance & drift-resolution smoke replay harness.

Exercises the end-to-end API flow across Author, Staff Reviewer, and Manager
via the API Gateway using Python 3.12 standard library only:
  - Auth login (Author, Staff, Manager)
  - API-055 repository commit listing
  - API-100 create document
  - API-105 create draft with pinned commit + optional verified source links
  - API-113 save draft content with If-Match optimistic concurrency
  - API-116 submit draft for review + GET review-context
  - API-120 Staff PASS decision
  - API-123 / API-124 Manager approval context + FINAL_APPROVE decision
  - API-127 Publish Version ({} + If-Match + Idempotency-Key), handling
    409 SOURCE_CHANGED_REVALIDATION_REQUIRED -> API-114 revalidation retry
  - Optional API-083 / API-085 S03 analysis-job and drift-issue inspection
  - Negative security/concurrency checks (403 role/RBAC guards, 412 stale ETag)

No credentials are hardcoded; supply configuration via CLI flags or LIV132_*
environment variables.
"""

from __future__ import annotations

import argparse
import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request
import uuid
from dataclasses import asdict, dataclass
from datetime import datetime, timezone
from typing import Any


@dataclass
class HttpResponse:
    status: int
    body: Any
    etag: str | None
    correlation_id: str | None


@dataclass
class StepEvidence:
    step: str
    api: str
    method: str
    path: str
    status: int
    code: str | None
    correlation_id: str | None
    passed: bool
    detail: str


class SmokeFailure(RuntimeError):
    pass


def env_or_default(name: str, default: str | None = None) -> str | None:
    val = os.environ.get(name)
    if val is not None and val.strip():
        return val.strip()
    return default


def api_request(
    base_url: str,
    method: str,
    path: str,
    *,
    token: str | None = None,
    payload: Any | None = None,
    if_match: str | None = None,
    idempotency_key: str | None = None,
    timeout: float = 20.0,
) -> HttpResponse:
    url = f"{base_url.rstrip('/')}{path}"
    headers: dict[str, str] = {
        "Accept": "application/json",
        "X-Correlation-ID": str(uuid.uuid4()),
    }
    data: bytes | None = None
    if payload is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(payload).encode("utf-8")
    if token:
        headers["Authorization"] = f"Bearer {token}"
    if if_match:
        headers["If-Match"] = if_match
    if idempotency_key:
        headers["Idempotency-Key"] = idempotency_key

    req = urllib.request.Request(url=url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8") if resp.readable() else ""
            parsed = json.loads(raw) if raw.strip() else None
            return HttpResponse(
                status=resp.status,
                body=parsed,
                etag=resp.headers.get("ETag"),
                correlation_id=resp.headers.get("X-Correlation-ID") or headers["X-Correlation-ID"],
            )
    except urllib.error.HTTPError as err:
        raw = err.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(raw) if raw.strip() else None
        except json.JSONDecodeError:
            parsed = {"raw": raw}
        return HttpResponse(
            status=err.code,
            body=parsed,
            etag=err.headers.get("ETag") if err.headers else None,
            correlation_id=(
                (err.headers.get("X-Correlation-ID") if err.headers else None)
                or headers["X-Correlation-ID"]
            ),
        )


def extract_code(body: Any) -> str | None:
    if isinstance(body, dict):
        code = body.get("code")
        return str(code) if code is not None else None
    return None


def extract_data(body: Any) -> dict[str, Any]:
    if isinstance(body, dict) and isinstance(body.get("data"), dict):
        return body["data"]
    if isinstance(body, dict):
        return body
    return {}


def login_actor(
    base_url: str,
    role_label: str,
    email: str,
    password: str,
    evidence: list[StepEvidence],
) -> str:
    resp = api_request(
        base_url,
        "POST",
        "/api/v1/auth/login",
        payload={"email": email, "password": password},
    )
    data = extract_data(resp.body)
    token = data.get("accessToken")
    passed = resp.status == 200 and isinstance(token, str) and len(token) > 0
    evidence.append(
        StepEvidence(
            step=f"login_{role_label}",
            api="API-002",
            method="POST",
            path="/api/v1/auth/login",
            status=resp.status,
            code=extract_code(resp.body),
            correlation_id=resp.correlation_id,
            passed=passed,
            detail=f"Authenticated {role_label}" if passed else f"Failed login for {role_label}: {resp.body}",
        )
    )
    if not passed or not isinstance(token, str):
        raise SmokeFailure(f"Login failed for {role_label} ({resp.status}): {resp.body}")
    return token


def record_assertion(
    evidence: list[StepEvidence],
    *,
    step: str,
    api: str,
    method: str,
    path: str,
    resp: HttpResponse,
    expected_statuses: tuple[int, ...],
    detail: str,
) -> None:
    passed = resp.status in expected_statuses
    evidence.append(
        StepEvidence(
            step=step,
            api=api,
            method=method,
            path=path,
            status=resp.status,
            code=extract_code(resp.body),
            correlation_id=resp.correlation_id,
            passed=passed,
            detail=detail if passed else f"{detail} | body={resp.body}",
        )
    )
    if not passed:
        raise SmokeFailure(f"Step '{step}' ({api}) failed: status={resp.status}, body={resp.body}")


def run_happy_path(args: argparse.Namespace, evidence: list[StepEvidence]) -> dict[str, Any]:
    author_token = login_actor(args.base_url, "author", args.author_email, args.author_password, evidence)
    staff_token = login_actor(args.base_url, "staff", args.staff_email, args.staff_password, evidence)
    manager_token = login_actor(args.base_url, "manager", args.manager_email, args.manager_password, evidence)

    # 1. API-055: Read repository commits on tracked branch
    encoded_ref = urllib.parse.quote(args.branch_ref, safe="")
    commits_path = f"/api/v1/repositories/{args.repo_connection_id}/commits?ref={encoded_ref}&size=5"
    commits_resp = api_request(args.base_url, "GET", commits_path, token=author_token)
    record_assertion(
        evidence,
        step="list_commits",
        api="API-055",
        method="GET",
        path=commits_path,
        resp=commits_resp,
        expected_statuses=(200,),
        detail="Fetched branch commit history",
    )
    commits_data = extract_data(commits_resp.body)
    items = commits_data.get("items") or []
    head_sha = items[0].get("sha") if items and isinstance(items[0], dict) else None
    if not head_sha:
        raise SmokeFailure("API-055 returned zero commits; cannot pin draft to HEAD SHA")

    # 2. API-100: Create Document
    stamp = datetime.now(timezone.utc).strftime("%Y%m%d-%H%M%S")
    doc_path = f"/api/v1/workspaces/{args.workspace_id}/documents"
    doc_resp = api_request(
        args.base_url,
        "POST",
        doc_path,
        token=author_token,
        idempotency_key=str(uuid.uuid4()),
        payload={
            "collectionId": args.collection_id,
            "repositoryConnectionId": args.repo_connection_id,
            "title": f"LIV-132 Smoke Guide {stamp}",
        },
    )
    record_assertion(
        evidence,
        step="create_document",
        api="API-100",
        method="POST",
        path=doc_path,
        resp=doc_resp,
        expected_statuses=(201,),
        detail="Created workspace document",
    )
    doc_id = extract_data(doc_resp.body).get("documentId")
    if not doc_id:
        raise SmokeFailure(f"Missing documentId in API-100 response: {doc_resp.body}")

    # 3. API-105: Create Draft
    draft_path = f"/api/v1/documents/{doc_id}/versions"
    draft_payload: dict[str, Any] = {
        "targetKind": "TRACKED_BRANCH",
        "targetRef": args.branch_ref,
        "explicitSha": head_sha,
        "sourceRelationship": "CODE_RELATED",
        "contentFormat": "MARKDOWN",
        "content": f"# Smoke Guide ({stamp})\n\nInitial verified draft at `{head_sha[:7]}`.",
    }
    if args.source_path:
        draft_payload["sourceLinks"] = [{"sourcePath": args.source_path}]

    draft_resp = api_request(
        args.base_url,
        "POST",
        draft_path,
        token=author_token,
        idempotency_key=str(uuid.uuid4()),
        payload=draft_payload,
    )
    record_assertion(
        evidence,
        step="create_draft",
        api="API-105",
        method="POST",
        path=draft_path,
        resp=draft_resp,
        expected_statuses=(201,),
        detail=f"Created draft pinned to {head_sha[:7]}",
    )
    version_id = extract_data(draft_resp.body).get("versionId")
    if not version_id:
        raise SmokeFailure(f"Missing versionId in API-105 response: {draft_resp.body}")

    # 4. Fetch version + ETag, save draft content (API-113)
    ver_path = f"/api/v1/document-versions/{version_id}"
    ver_resp = api_request(args.base_url, "GET", ver_path, token=author_token)
    record_assertion(
        evidence,
        step="get_draft_version",
        api="API-106",
        method="GET",
        path=ver_path,
        resp=ver_resp,
        expected_statuses=(200,),
        detail="Loaded draft version and strong ETag",
    )
    etag = ver_resp.etag
    if not etag:
        raise SmokeFailure("Missing ETag from GET document-version")

    save_path = f"/api/v1/document-versions/{version_id}/content"
    save_resp = api_request(
        args.base_url,
        "PATCH",
        save_path,
        token=author_token,
        if_match=etag,
        payload={
            "contentFormat": "MARKDOWN",
            "content": f"# Smoke Guide ({stamp})\n\nUpdated draft content with verified source checkpoint.",
        },
    )
    record_assertion(
        evidence,
        step="save_draft_content",
        api="API-113",
        method="PATCH",
        path=save_path,
        resp=save_resp,
        expected_statuses=(200,),
        detail="Saved draft Markdown with If-Match",
    )
    etag = save_resp.etag or etag

    # 5. API-116: Submit for Review
    submit_path = f"/api/v1/document-versions/{version_id}/submit"
    submit_resp = api_request(
        args.base_url,
        "POST",
        submit_path,
        token=author_token,
        if_match=etag,
        idempotency_key=str(uuid.uuid4()),
        payload={"note": "Submitted via LIV-132 smoke replay"},
    )
    record_assertion(
        evidence,
        step="submit_for_review",
        api="API-116",
        method="POST",
        path=submit_path,
        resp=submit_resp,
        expected_statuses=(200,),
        detail="Submitted draft to Staff Review",
    )

    # 6. Staff Reviewer: GET review-context + POST staff-decisions PASS
    rev_ctx_path = f"/api/v1/document-versions/{version_id}/review-context"
    rev_ctx_resp = api_request(args.base_url, "GET", rev_ctx_path, token=staff_token)
    record_assertion(
        evidence,
        step="get_review_context",
        api="API-116",
        method="GET",
        path=rev_ctx_path,
        resp=rev_ctx_resp,
        expected_statuses=(200,),
        detail="Loaded Staff Review context",
    )
    staff_etag = rev_ctx_resp.etag
    if not staff_etag:
        raise SmokeFailure("Missing ETag from review-context")

    staff_dec_path = f"/api/v1/document-versions/{version_id}/staff-decisions"
    staff_dec_resp = api_request(
        args.base_url,
        "POST",
        staff_dec_path,
        token=staff_token,
        if_match=staff_etag,
        idempotency_key=str(uuid.uuid4()),
        payload={
            "decision": "PASS",
            "feedback": "Verified source diff & evidence via LIV-132 smoke",
            "evidenceRefs": [],
        },
    )
    record_assertion(
        evidence,
        step="staff_pass_decision",
        api="API-120",
        method="POST",
        path=staff_dec_path,
        resp=staff_dec_resp,
        expected_statuses=(200,),
        detail="Staff Review PASS -> MANAGER_APPROVAL",
    )

    # 7. Manager: GET approval-context + POST manager-decisions FINAL_APPROVE
    app_ctx_path = f"/api/v1/document-versions/{version_id}/approval-context"
    app_ctx_resp = api_request(args.base_url, "GET", app_ctx_path, token=manager_token)
    record_assertion(
        evidence,
        step="get_approval_context",
        api="API-123",
        method="GET",
        path=app_ctx_path,
        resp=app_ctx_resp,
        expected_statuses=(200,),
        detail="Loaded Manager Approval context",
    )
    mgr_etag = app_ctx_resp.etag
    if not mgr_etag:
        raise SmokeFailure("Missing ETag from approval-context")

    mgr_dec_path = f"/api/v1/document-versions/{version_id}/manager-decisions"
    mgr_dec_resp = api_request(
        args.base_url,
        "POST",
        mgr_dec_path,
        token=manager_token,
        if_match=mgr_etag,
        idempotency_key=str(uuid.uuid4()),
        payload={
            "decision": "FINAL_APPROVE",
            "reason": "Approved via LIV-132 smoke",
            "evidenceRefs": [],
        },
    )
    record_assertion(
        evidence,
        step="manager_final_approve",
        api="API-124",
        method="POST",
        path=mgr_dec_path,
        resp=mgr_dec_resp,
        expected_statuses=(200,),
        detail="Manager FINAL_APPROVE -> APPROVED",
    )
    pub_etag = mgr_dec_resp.etag or mgr_etag

    # 8. Manager: POST publish (API-127), retrying through API-114 if 409 SOURCE_CHANGED_REVALIDATION_REQUIRED
    pub_path = f"/api/v1/document-versions/{version_id}/publish"
    pub_resp = api_request(
        args.base_url,
        "POST",
        pub_path,
        token=manager_token,
        if_match=pub_etag,
        idempotency_key=str(uuid.uuid4()),
        payload={},
    )
    if pub_resp.status == 409 and extract_code(pub_resp.body) == "SOURCE_CHANGED_REVALIDATION_REQUIRED":
        evidence.append(
            StepEvidence(
                step="publish_blocked_stale",
                api="API-127",
                method="POST",
                path=pub_path,
                status=pub_resp.status,
                code=extract_code(pub_resp.body),
                correlation_id=pub_resp.correlation_id,
                passed=True,
                detail="409 SOURCE_CHANGED_REVALIDATION_REQUIRED triggered API-114 path",
            )
        )
        reval_path = f"/api/v1/document-versions/{version_id}/revalidations"
        refresh_ctx = api_request(args.base_url, "GET", app_ctx_path, token=manager_token)
        reval_resp = api_request(
            args.base_url,
            "POST",
            reval_path,
            token=manager_token,
            if_match=refresh_ctx.etag or pub_etag,
        )
        record_assertion(
            evidence,
            step="revalidate_before_publish",
            api="API-114",
            method="POST",
            path=reval_path,
            resp=reval_resp,
            expected_statuses=(200,),
            detail="Executed API-114 source revalidation",
        )
        pub_etag = reval_resp.etag or refresh_ctx.etag or pub_etag
        pub_resp = api_request(
            args.base_url,
            "POST",
            pub_path,
            token=manager_token,
            if_match=pub_etag,
            idempotency_key=str(uuid.uuid4()),
            payload={},
        )

    record_assertion(
        evidence,
        step="publish_version",
        api="API-127",
        method="POST",
        path=pub_path,
        resp=pub_resp,
        expected_statuses=(200,),
        detail="Published document version (PUBLISHED)",
    )

    # 9. Optional S03 inspection checks
    if args.analysis_job_id:
        job_path = f"/api/v1/analysis-jobs/{urllib.parse.quote(args.analysis_job_id)}"
        job_resp = api_request(args.base_url, "GET", job_path, token=author_token)
        record_assertion(
            evidence,
            step="inspect_s03_analysis_job",
            api="API-083",
            method="GET",
            path=job_path,
            resp=job_resp,
            expected_statuses=(200,),
            detail="Inspected S03 analysis job traceability",
        )

    if args.drift_issue_id:
        drift_path = f"/api/v1/drift-issues/{urllib.parse.quote(args.drift_issue_id)}"
        drift_resp = api_request(args.base_url, "GET", drift_path, token=author_token)
        record_assertion(
            evidence,
            step="inspect_s03_drift_issue",
            api="API-085",
            method="GET",
            path=drift_path,
            resp=drift_resp,
            expected_statuses=(200,),
            detail="Inspected S03 drift issue status",
        )

    return {
        "documentId": doc_id,
        "versionId": version_id,
        "pinnedSha": head_sha,
    }


def run_negative_checks(
    args: argparse.Namespace,
    created: dict[str, Any] | None,
    evidence: list[StepEvidence],
) -> None:
    author_token = login_actor(args.base_url, "author_neg", args.author_email, args.author_password, evidence)
    staff_token = login_actor(args.base_url, "staff_neg", args.staff_email, args.staff_password, evidence)

    version_id = (created or {}).get("versionId") or args.negative_version_id
    if not version_id:
        raise SmokeFailure("Negative checks require a versionId from happy path or --negative-version-id")

    # 1. Author attempting API-127 publish -> 403
    pub_path = f"/api/v1/document-versions/{version_id}/publish"
    author_pub = api_request(
        args.base_url,
        "POST",
        pub_path,
        token=author_token,
        if_match=f'"{version_id}:revision-999"',
        idempotency_key=str(uuid.uuid4()),
        payload={},
    )
    record_assertion(
        evidence,
        step="negative_author_publish_forbidden",
        api="API-127",
        method="POST",
        path=pub_path,
        resp=author_pub,
        expected_statuses=(403,),
        detail="Confirmed Author receives 403 when attempting Publish",
    )

    # 2. Staff Reviewer attempting API-124 manager decision -> 403
    mgr_path = f"/api/v1/document-versions/{version_id}/manager-decisions"
    staff_mgr = api_request(
        args.base_url,
        "POST",
        mgr_path,
        token=staff_token,
        if_match=f'"{version_id}:revision-999"',
        idempotency_key=str(uuid.uuid4()),
        payload={"decision": "FINAL_APPROVE", "reason": "Unauthorized check", "evidenceRefs": []},
    )
    record_assertion(
        evidence,
        step="negative_staff_manager_decision_forbidden",
        api="API-124",
        method="POST",
        path=mgr_path,
        resp=staff_mgr,
        expected_statuses=(403,),
        detail="Confirmed Staff Reviewer receives 403 on Manager decision",
    )

    # 3. Author PATCH content with stale If-Match -> 409 / 412
    save_path = f"/api/v1/document-versions/{version_id}/content"
    stale_patch = api_request(
        args.base_url,
        "PATCH",
        save_path,
        token=author_token,
        if_match=f'"{version_id}:revision-0"',
        payload={"contentFormat": "MARKDOWN", "content": "# Stale test"},
    )
    record_assertion(
        evidence,
        step="negative_stale_if_match_rejected",
        api="API-113",
        method="PATCH",
        path=save_path,
        resp=stale_patch,
        expected_statuses=(409, 412),
        detail="Confirmed stale If-Match / state conflict returns 409 or 412",
    )


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Replay multi-actor LIV-132 governance & S03 traceability smoke checks against the API Gateway.",
    )
    parser.add_argument(
        "--mode",
        choices=("happy", "negative", "all"),
        default="all",
        help="Check suite to execute (default: all).",
    )
    parser.add_argument(
        "--base-url",
        default=env_or_default("LIV132_BASE_URL", "http://localhost:8080"),
        help="Gateway base URL (env: LIV132_BASE_URL, default: http://localhost:8080).",
    )
    parser.add_argument(
        "--workspace-id",
        default=env_or_default("LIV132_WORKSPACE_ID"),
        help="Target workspace UUID (env: LIV132_WORKSPACE_ID).",
    )
    parser.add_argument(
        "--repo-connection-id",
        default=env_or_default("LIV132_REPO_CONNECTION_ID"),
        help="Verified repository connection UUID (env: LIV132_REPO_CONNECTION_ID).",
    )
    parser.add_argument(
        "--collection-id",
        default=env_or_default("LIV132_COLLECTION_ID"),
        help="Document collection UUID (env: LIV132_COLLECTION_ID).",
    )
    parser.add_argument(
        "--branch-ref",
        default=env_or_default("LIV132_BRANCH_REF", "refs/heads/main"),
        help="Tracked branch ref (env: LIV132_BRANCH_REF, default: refs/heads/main).",
    )
    parser.add_argument(
        "--source-path",
        default=env_or_default("LIV132_SOURCE_PATH"),
        help="Optional existing repo file path to link on Create Draft (env: LIV132_SOURCE_PATH).",
    )
    parser.add_argument(
        "--analysis-job-id",
        default=env_or_default("LIV132_ANALYSIS_JOB_ID"),
        help="Optional S03 analysis job ID to inspect (env: LIV132_ANALYSIS_JOB_ID).",
    )
    parser.add_argument(
        "--drift-issue-id",
        default=env_or_default("LIV132_DRIFT_ISSUE_ID"),
        help="Optional S03 drift issue ID to inspect (env: LIV132_DRIFT_ISSUE_ID).",
    )
    parser.add_argument(
        "--negative-version-id",
        default=env_or_default("LIV132_NEGATIVE_VERSION_ID"),
        help="Version UUID used when running --mode negative standalone.",
    )
    parser.add_argument(
        "--author-email",
        default=env_or_default("LIV132_AUTHOR_EMAIL"),
        help="Author actor email (env: LIV132_AUTHOR_EMAIL).",
    )
    parser.add_argument(
        "--author-password",
        default=env_or_default("LIV132_AUTHOR_PASSWORD"),
        help="Author actor password (env: LIV132_AUTHOR_PASSWORD).",
    )
    parser.add_argument(
        "--staff-email",
        default=env_or_default("LIV132_STAFF_EMAIL"),
        help="Staff Reviewer actor email (env: LIV132_STAFF_EMAIL).",
    )
    parser.add_argument(
        "--staff-password",
        default=env_or_default("LIV132_STAFF_PASSWORD"),
        help="Staff Reviewer actor password (env: LIV132_STAFF_PASSWORD).",
    )
    parser.add_argument(
        "--manager-email",
        default=env_or_default("LIV132_MANAGER_EMAIL"),
        help="Manager actor email (env: LIV132_MANAGER_EMAIL).",
    )
    parser.add_argument(
        "--manager-password",
        default=env_or_default("LIV132_MANAGER_PASSWORD"),
        help="Manager actor password (env: LIV132_MANAGER_PASSWORD).",
    )
    return parser


def validate_args(args: argparse.Namespace) -> list[str]:
    missing: list[str] = []
    common_req = [
        ("author_email", "LIV132_AUTHOR_EMAIL"),
        ("author_password", "LIV132_AUTHOR_PASSWORD"),
        ("staff_email", "LIV132_STAFF_EMAIL"),
        ("staff_password", "LIV132_STAFF_PASSWORD"),
    ]
    if args.mode in ("happy", "all"):
        common_req.extend(
            [
                ("manager_email", "LIV132_MANAGER_EMAIL"),
                ("manager_password", "LIV132_MANAGER_PASSWORD"),
                ("workspace_id", "LIV132_WORKSPACE_ID"),
                ("repo_connection_id", "LIV132_REPO_CONNECTION_ID"),
                ("collection_id", "LIV132_COLLECTION_ID"),
            ]
        )
    elif not args.negative_version_id:
        common_req.append(("negative_version_id", "LIV132_NEGATIVE_VERSION_ID"))

    for attr, env_name in common_req:
        if not getattr(args, attr):
            missing.append(env_name)
    return missing


def main() -> int:
    parser = build_parser()
    args = parser.parse_args()
    missing = validate_args(args)
    if missing:
        print(
            json.dumps(
                {
                    "ok": False,
                    "error": "Missing required configuration environment variables or CLI flags",
                    "missing": missing,
                },
                indent=2,
            ),
            file=sys.stderr,
        )
        return 2

    evidence: list[StepEvidence] = []
    created: dict[str, Any] | None = None
    try:
        if args.mode in ("happy", "all"):
            created = run_happy_path(args, evidence)
        if args.mode in ("negative", "all"):
            run_negative_checks(args, created, evidence)
        print(
            json.dumps(
                {
                    "ok": True,
                    "mode": args.mode,
                    "baseUrl": args.base_url,
                    "created": created,
                    "steps": [asdict(item) for item in evidence],
                },
                indent=2,
            )
        )
        return 0
    except SmokeFailure as exc:
        print(
            json.dumps(
                {
                    "ok": False,
                    "mode": args.mode,
                    "baseUrl": args.base_url,
                    "error": str(exc),
                    "created": created,
                    "steps": [asdict(item) for item in evidence],
                },
                indent=2,
            ),
            file=sys.stderr,
        )
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
