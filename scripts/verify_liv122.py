"""Verify the LIV-122 internal HTTP flow with S01-issued tokens and trusted TLS."""

import argparse
import base64
import getpass
import json
import math
import os
import re
import ssl
import sys
import time
from datetime import datetime
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlsplit
from urllib.request import HTTPSHandler, HTTPRedirectHandler, ProxyHandler, Request, build_opener
from uuid import UUID, uuid4


class NoRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


def https_origin(value):
    url = urlsplit(value)
    if (url.scheme != "https" or not url.hostname or url.username or url.password
            or url.path not in ("", "/") or url.query or url.fragment):
        raise argparse.ArgumentTypeError("Use a bare HTTPS origin with no credentials.")
    return value.rstrip("/")


def uuid_value(value):
    return str(UUID(value))


def post(opener, origin, path, payload, credential, expected_status, expected_code):
    correlation = str(uuid4())
    request = Request(origin + path, data=json.dumps(payload).encode(), method="POST", headers={
        "Authorization": credential,
        "Content-Type": "application/json",
        "X-Correlation-ID": correlation,
    })
    started = time.perf_counter()
    try:
        response = opener.open(request, timeout=20)
    except HTTPError as failure:
        response = failure
    with response:
        status = response.status
        document = json.loads(response.read(128 * 1024))
        media_type = response.headers.get_content_type()
        response_correlation = response.headers.get("X-Correlation-ID")
        cache_control = response.headers.get("Cache-Control")
    expected_media = "application/json" if 200 <= expected_status < 300 else "application/problem+json"
    if status != expected_status or document.get("code") != expected_code or media_type != expected_media:
        raise RuntimeError(
            f"{path}: expected {expected_status}/{expected_code}/{expected_media}, got HTTP {status}. "
            f"Correlation ID: {correlation}"
        )
    if path.startswith("/internal/v1/source/"):
        if response_correlation != correlation or cache_control != "no-store":
            raise RuntimeError(f"{path}: missing cache or correlation header. Correlation ID: {correlation}")
        if expected_status >= 400 and ("data" in document or document.get("correlationId") != correlation):
            raise RuntimeError(f"{path}: invalid Problem Details. Correlation ID: {correlation}")
    return document.get("data"), round((time.perf_counter() - started) * 1000, 1)


def verify(args):
    trust = ssl.create_default_context(cafile=args.ca_file)
    opener = build_opener(ProxyHandler({}), HTTPSHandler(context=trust), NoRedirect())
    secret_names = {"s03": "LIV122_S03_SECRET", "s04": "LIV122_S04_SECRET"}
    secrets = {user: os.environ.get(name) or getpass.getpass(f"{user} workload secret: ")
               for user, name in secret_names.items()}
    connection = {"tenantId": args.tenant, "workspaceId": args.workspace, "repositoryConnectionId": args.connection}
    target = dict(repositoryConnectionId=args.connection, targetKind=args.target_kind, targetRef=args.ref)
    resolve_path = "/internal/v1/source/resolve"
    validate_path = "/internal/v1/source/validate"
    measurements = {"issue_s03_ms": [], "resolve_ms": [], "issue_s04_ms": [], "validate_ms": []}

    def issue(user, operation, path, *, workspace=args.workspace, repository=args.connection):
        basic = base64.b64encode(f"{user}:{secrets[user]}".encode()).decode("ascii")
        token, latency = post(opener, args.s01, "/internal/v1/auth/service-tokens", {
            "audience": "livingdocs-s02-internal", "operation": "source:" + operation, "method": "POST",
            "path": path, "tenantId": args.tenant, "workspaceId": workspace, "repositoryConnectionId": repository,
        }, "Basic " + basic, 200, "SERVICE_TOKEN_ISSUED")
        return "Bearer " + token["accessToken"], latency

    validation_ids = set()
    for _ in range(args.samples):
        resolve_jwt, s03_latency = issue("s03", "resolve", resolve_path)
        snapshot, resolve_latency = post(opener, args.s02, resolve_path, target, resolve_jwt, 200, "SOURCE_RESOLVED")
        sha = snapshot["resolvedSha"]
        if sha != args.expected_sha:
            raise RuntimeError("Resolved SHA does not match the expected GitHub head.")
        bound = dict(target, boundHeadSha=sha, configRevision=snapshot["configRevision"])
        validate_jwt, s04_latency = issue("s04", "validate", validate_path)
        receipt, validate_latency = post(opener, args.s02, validate_path, bound, validate_jwt, 200, "SOURCE_VALIDATED")
        for key, expected in (connection | {"targetKind": args.target_kind, "targetRef": args.ref}).items():
            if snapshot.get(key) != expected or receipt.get(key) != expected:
                raise RuntimeError(f"Source response violates the {key} binding.")
        if (receipt["validationStatus"], receipt["reason"], receipt["validatedHeadSha"], receipt["configRevision"]) != (
                "PASS", "CURRENT", sha, snapshot["configRevision"]):
            raise RuntimeError("API-070 did not return evidence for the requested binding.")
        validation_id = str(UUID(receipt["validationId"]))
        if (validation_id in validation_ids or not re.fullmatch(r"[1-9][0-9]{0,18}", receipt["sourceRevision"])
                or datetime.fromisoformat(receipt["expiresAt"]) <= datetime.fromisoformat(receipt["checkedAt"])):
            raise RuntimeError("API-070 returned repeated or invalid evidence.")
        validation_ids.add(validation_id)
        for key, ms in zip(measurements, (s03_latency, resolve_latency, s04_latency, validate_latency), strict=True):
            measurements[key].append(ms)

    post(opener, args.s02, validate_path, bound, resolve_jwt, 403, "FORBIDDEN_SCOPE")
    post(opener, args.s02, resolve_path, target, validate_jwt, 403, "FORBIDDEN_SCOPE")
    post(opener, args.s02, resolve_path, dict(target, repositoryConnectionId=str(uuid4())),
         resolve_jwt, 403, "FORBIDDEN_SCOPE")
    out_of_scope = args.other_workspace or str(uuid4())
    wrong_scope_jwt, _ = issue("s03", "resolve", resolve_path, workspace=out_of_scope)
    post(opener, args.s02, resolve_path, target, wrong_scope_jwt, 404, "UNKNOWN_CONNECTION")
    wrong_scope_jwt, _ = issue("s04", "validate", validate_path, workspace=out_of_scope)
    post(opener, args.s02, validate_path, bound, wrong_scope_jwt, 404, "UNKNOWN_CONNECTION")
    if args.target_kind == "TRACKED_BRANCH":
        missing_ref = f"refs/heads/liv122-unknown-{uuid4()}"
        post(opener, args.s02, resolve_path, dict(target, targetRef=missing_ref),
             resolve_jwt, 404, "UNKNOWN_REF")
        post(opener, args.s02, validate_path, dict(bound, targetRef=missing_ref),
             validate_jwt, 404, "UNKNOWN_REF")
    previous = args.previous_sha
    if previous == sha:
        raise RuntimeError("GitHub head has not changed since the previous observation.")
    rejected = previous or ("b" if sha != "b" * 40 else "a") * 40
    resolve_jwt, _ = issue("s03", "resolve", resolve_path)
    post(opener, args.s02, resolve_path, dict(target, explicitSha=rejected), resolve_jwt, 409, "STALE_SHA")
    validate_jwt, _ = issue("s04", "validate", validate_path)
    post(opener, args.s02, validate_path, dict(bound, boundHeadSha=rejected), validate_jwt, 409, "STALE_SHA")
    if args.unavailable_connection:
        unavailable_jwt, _ = issue("s03", "resolve", resolve_path, repository=args.unavailable_connection)
        post(opener, args.s02, resolve_path, dict(target, repositoryConnectionId=args.unavailable_connection),
             unavailable_jwt, 503, "SOURCE_UNAVAILABLE")
    if args.unavailable_config_revision:
        unavailable_jwt, _ = issue("s04", "validate", validate_path, repository=args.unavailable_connection)
        post(opener, args.s02, validate_path, dict(bound, repositoryConnectionId=args.unavailable_connection,
                                                  configRevision=args.unavailable_config_revision),
             unavailable_jwt, 503, "SOURCE_UNAVAILABLE")

    def summarize(values):
        ordered = sorted(values)
        return {"count": len(ordered), "p50": ordered[math.ceil(len(ordered) * .50) - 1],
                "p95": ordered[math.ceil(len(ordered) * .95) - 1],
                "p99": ordered[math.ceil(len(ordered) * .99) - 1], "max": ordered[-1]}

    return {
        "scope": connection, "ref": args.ref, "targetKind": args.target_kind,
        "resolvedSha": sha, "validationId": receipt["validationId"], "sourceRevision": receipt["sourceRevision"],
        "checks": {"current": "PASS", "wrong_operation": "403", "wrong_repository": "403",
                   "wrong_workspace": "404", "stale_sha": "409",
                   "unknown_ref": "404" if args.target_kind == "TRACKED_BRANCH" else "NOT_RUN",
                   "stale_sha_input": "prior_observation" if previous else "different_expected_sha",
                   "unavailable_resolve": "503" if args.unavailable_connection else "NOT_RUN",
                   "unavailable_validate": "503" if args.unavailable_config_revision else "NOT_RUN"},
        "http_latency_ms": {key: summarize(values) for key, values in measurements.items()},
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--s01", type=https_origin, required=True)
    parser.add_argument("--s02", type=https_origin, required=True)
    parser.add_argument("--ca-file")
    for flag in ("tenant", "workspace", "connection", "other-workspace", "unavailable-connection"):
        parser.add_argument("--" + flag, type=uuid_value, required=flag in {"tenant", "workspace", "connection"})
    parser.add_argument("--target-kind", choices=("TRACKED_BRANCH", "PR"), default="TRACKED_BRANCH")
    parser.add_argument("--ref", default="refs/heads/main")
    parser.add_argument("--expected-sha", required=True, help="Current SHA verified independently on GitHub.")
    parser.add_argument("--unavailable-config-revision", help="Config revision of the unavailable test connection.")
    parser.add_argument("--previous-sha", help="SHA from the prior evidence for the same verified source target.")
    parser.add_argument("--samples", type=int, default=3)
    parser.add_argument("--output", type=Path)
    args = parser.parse_args()
    if args.samples < 1:
        parser.error("--samples must be positive")
    if args.unavailable_config_revision and not args.unavailable_connection:
        parser.error("--unavailable-config-revision requires --unavailable-connection")
    for sha in (args.expected_sha, args.previous_sha):
        if sha and not re.fullmatch(r"(?!0{40}$)[0-9a-f]{40}", sha):
            parser.error("Expected a nonzero lowercase SHA with 40 hexadecimal digits.")
    try:
        evidence = json.dumps(verify(args), indent=2)
    except (OSError, ValueError, KeyError, TypeError, RuntimeError) as failure:
        print(f"LIV-122 failed: {failure}", file=sys.stderr)
        return 1
    if args.output:
        args.output.write_text(evidence + "\n", encoding="utf-8")
    print(evidence)
    return 0


if __name__ == "__main__":
    sys.exit(main())
