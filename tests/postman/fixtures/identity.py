"""Identity and workspace profile values. Never persist credentials here."""

import argparse
import base64
import getpass
import os
import re
import secrets
import uuid
from pathlib import Path


def required(name, *, secret=False):
    value = os.getenv(name)
    if not value and os.isatty(0):
        value = (getpass.getpass if secret else input)(f"{name}: ")
    if not value:
        raise SystemExit(f"{name} is required")
    return value


def scope_id(name):
    value = required(name)
    if not re.fullmatch(r"[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}", value):
        raise SystemExit(f"{name} must be a UUID")
    return str(uuid.UUID(value))


def local_url(name, port, dynamic=False):
    url = (os.getenv(name) or f"http://127.0.0.1:{port}").removesuffix("/")
    match = re.fullmatch(r"http://(?:127\.0\.0\.1|localhost):([0-9]{2,5})", url)
    if not match or not (0 < int(match[1]) <= 65535) or (not dynamic and match[1] != str(port)):
        raise SystemExit(f"Invalid loopback URL for {name}")
    return url


def access_context(args, base, gateway):
    fields = dict(
        baseUrl=base,
        gatewayUrl=gateway,
        runProvisioned=str(args.provisioned).lower(),
        runRevoked="false",
        runGateway="false",
        runExpired="false",
    )
    for key, suffix in {
        "provisionedEmail": "PROVISIONED_EMAIL",
        "provisionedPassword": "PROVISIONED_PASSWORD",
        "expectedTenantId": "TENANT_ID",
        "expectedReviewWorkspaceId": "REVIEW_WORKSPACE_ID",
        "expectedOtherWorkspaceId": "OTHER_WORKSPACE_ID",
        "pendingRepositoryId": "PENDING_REPOSITORY_ID",
    }.items():
        fields[key] = ""
        if args.provisioned:
            name = "LIV138_" + suffix
            fields[key] = (
                scope_id(name) if suffix.endswith("_ID") else required(name, secret=key.endswith("Password"))
            )
    if args.provisioned and fields["expectedReviewWorkspaceId"] == fields["expectedOtherWorkspaceId"]:
        raise SystemExit("Distinct workspaces are required")
    return fields


def internal(base, gateway):
    email = required("LIV138_PR2_B_EMAIL")
    workspace = scope_id("LIV138_PR2_WORKSPACE_ID")
    other = scope_id("LIV138_PR2_OTHER_WORKSPACE_ID")
    if "@" not in email or workspace == other:
        raise SystemExit("Email and distinct workspaces are required")
    directory = Path(os.getenv("LIV138_PR2_SECRET_DIR") or Path.home() / ".livingdocs-pr2")
    fields = dict(
        s01Base=base,
        gatewayUrl=gateway,
        bEmail=email,
        bPassword=required("LIV138_PR2_B_PASSWORD", secret=True),
        tenantId=scope_id("LIV138_PR2_TENANT_ID"),
        workspaceId=workspace,
        otherWorkspaceId=other,
        repositoryConnectionId=scope_id("LIV138_PR2_REPOSITORY_ID"),
        invalidWorkloadBasic=base64.b64encode(b"s02:wrong-secret").decode(),
    )
    for workload in ("s02", "s03", "s04"):
        path = directory / f"{workload}.secret"
        if path.is_symlink() or not path.is_file():
            raise SystemExit("Missing regular workload file")
        secret = path.read_text().strip()
        if not secret:
            raise SystemExit("Empty workload credential")
        fields[workload + "WorkloadBasic"] = base64.b64encode(f"{workload}:{secret}".encode()).decode()
    return fields


def prepare(profile, argv):
    parser = argparse.ArgumentParser(prog=f"prepare --profile {profile}", allow_abbrev=False)
    if profile == "access-context":
        mode = parser.add_mutually_exclusive_group()
        mode.add_argument("--baseline", action="store_true")
        mode.add_argument("--provisioned", action="store_true")
    if profile == "session":
        parser.add_argument("--gateway", default="http://127.0.0.1:8080")
        parser.add_argument("--origin", default="http://127.0.0.1:8080")
        parser.add_argument("--ci", action="store_true")
    args = parser.parse_args(argv)
    if profile == "session":
        if args.gateway != "http://127.0.0.1:8080" or args.origin != args.gateway:
            parser.error("Expected the matching loopback Gateway and Origin")
        return dict(
            gatewayUrl=args.gateway,
            origin=args.origin,
            email=f"liv187-session-{uuid.uuid4()}@example.test",
            password=secrets.token_urlsafe(24) + "Aa1!",
        )
    if profile in ("owner-reads", "onboarding"):
        onboard = profile == "onboarding"
        prefix = "LIV163_" if onboard else "LIV187_"
        email = required(prefix + "OWNER_EMAIL").strip()
        if not re.fullmatch(r"[^@\s]+@[^@\s]+", email):
            parser.error("Invalid Owner email")
        fields = dict(
            ownerEmail=email,
            tenantId=scope_id(prefix + "TENANT_ID"),
            ownerPassword=required(prefix + "OWNER_PASSWORD", secret=True),
            gatewayUrl=local_url("GATEWAY_BASE_URL", 8080),
        )
        if onboard:
            fields.update(
                recipientEmail=f"liv163-{uuid.uuid4()}@example.test",
                recipientPassword=secrets.token_hex(24),
                workspaceKey=str(uuid.uuid4()),
            )
        else:
            fields.update(
                workspaceId=scope_id("LIV187_WORKSPACE_ID"),
                strangerEmail=f"liv187-{uuid.uuid4()}@example.test",
                strangerPassword=secrets.token_urlsafe(24) + "Aa1!",
            )
        return fields
    dynamic = profile == "access-context"
    base = local_url("S01_BASE_URL", 8081, dynamic)
    if profile == "register":
        return {"baseUrl": base}
    gateway = local_url("GATEWAY_BASE_URL", 8080, dynamic)
    if profile == "login":
        return dict(baseUrl=base, gatewayUrl=gateway)
    if dynamic:
        return access_context(args, base, gateway)
    if profile == "internal-authorization":
        return internal(base, gateway)
    parser.error("Unknown identity profile")
