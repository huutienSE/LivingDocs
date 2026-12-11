#!/usr/bin/env python3
"""Prepare a private Newman environment for LIV-191 on a loopback Gateway."""

import argparse
import getpass
import json
import os
from pathlib import Path
import secrets
import tempfile
import urllib.parse
import urllib.request
import uuid


def fixture_password():
    return secrets.token_urlsafe(24) + "Aa1!"


def ci_admin(gateway):
    email = f"liv191-ci-admin-{uuid.uuid4()}@example.test"
    password = fixture_password()
    request = urllib.request.Request(
        gateway + "/api/v1/auth/register",
        data=json.dumps({"email": email, "password": password}).encode(),
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(request, timeout=10) as response:
        identity = str(uuid.UUID(json.load(response)["data"]["identityId"]))
    return email, password, identity


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gateway-url", default="http://127.0.0.1:8080")
    parser.add_argument("--ci", action="store_true", help="register Admin fixture in a fresh CI database")
    args = parser.parse_args()
    gateway = args.gateway_url.rstrip("/")
    uri = urllib.parse.urlparse(gateway)
    if (uri.scheme not in {"http", "https"} or uri.hostname not in {"localhost", "127.0.0.1", "::1"}
            or uri.username or uri.password or uri.query or uri.fragment or uri.path):
        parser.error("--gateway-url must be a loopback HTTP(S) origin")

    if args.ci:
        email, password, admin_id = ci_admin(gateway)
    else:
        with open("/dev/tty", encoding="utf-8") as terminal:
            print("Email Platform Admin hiện có: ", end="", file=os.sys.stderr, flush=True)
            email = terminal.readline().strip()
        password = getpass.getpass("Mật khẩu Platform Admin: ")
        admin_id = ""
    if not email or not password:
        parser.error("email and password are required")

    tag = uuid.uuid4().hex[:12]
    values = {
        "gatewayUrl": gateway,
        "adminEmail": email,
        "adminPassword": password,
        "adminIdentityId": admin_id,
        "requesterEmail": f"liv191-requester-{tag}@example.test",
        "requesterPassword": fixture_password(),
        "otherEmail": f"liv191-other-{tag}@example.test",
        "otherPassword": fixture_password(),
        "approvalOrganization": f"LIV-191 approval {tag}",
        "rejectionOrganization": f"LIV-191 rejection {tag}",
        **{key: str(uuid.uuid4()) for key in (
            "adminSubmitKey", "approvalSubmitKey", "approvalDecisionKey", "staleKey",
            "rejectionSubmitKey", "rejectionDecisionKey", "resubmitKey", "closeResubmissionKey",
        )},
    }
    directory = Path(tempfile.mkdtemp(prefix="liv191-postman-"))
    path = directory / "PRIVATE.postman_environment.json"
    document = {
        "name": "LIV-191 local private",
        "_postman_variable_scope": "environment",
        "values": [
            {"key": key, "value": value, "enabled": True,
             "type": "secret" if key.endswith("Password") else "default"}
            for key, value in values.items()
        ],
    }
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, "w", encoding="utf-8") as output:
        json.dump(document, output, indent=2)
        output.write("\n")
    print(path)


if __name__ == "__main__":
    main()
