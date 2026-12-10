#!/usr/bin/env python3
"""Build a private LIV-192 Newman environment from an existing local Platform Admin."""

import argparse
import getpass
import json
import os
from pathlib import Path
import secrets
import sys
import tempfile
from urllib.parse import urlparse
import uuid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gateway-url", default="http://127.0.0.1:8080")
    parser.add_argument("--admin-environment", type=Path, help="reuse Admin credentials from a private LIV-191 environment")
    args = parser.parse_args()
    gateway = args.gateway_url.rstrip("/")
    origin = urlparse(gateway)
    if (origin.scheme not in {"http", "https"} or origin.hostname not in {"localhost", "127.0.0.1", "::1"}
            or origin.username or origin.password or origin.query or origin.fragment or origin.path):
        parser.error("--gateway-url must be a loopback HTTP(S) origin")

    if args.admin_environment:
        if args.admin_environment.stat().st_mode & 0o077:
            parser.error("Admin environment must be readable only by its owner")
        saved = json.loads(args.admin_environment.read_text(encoding="utf-8"))
        admin = {value["key"]: value["value"] for value in saved["values"]}
        email, password = admin.get("adminEmail"), admin.get("adminPassword")
    else:
        print("Email Platform Admin hiện có: ", file=sys.stderr, end="", flush=True)
        with open("/dev/tty", encoding="utf-8") as terminal:
            email = terminal.readline().strip()
        password = getpass.getpass("Mật khẩu Platform Admin: ")
    if not email or not password:
        parser.error("Platform Admin email and password are required")

    tag = uuid.uuid4().hex[:12]
    data = {
        "gatewayUrl": gateway,
        "adminEmail": email,
        "adminPassword": password,
        "requesterEmail": f"liv192-requester-{tag}@example.test",
        "requesterPassword": secrets.token_urlsafe(24) + "Aa1!",
        "joinerEmail": f"liv192-joiner-{tag}@example.test",
        "joinerPassword": secrets.token_urlsafe(24) + "Aa1!",
        "tenantName": f"LIV-192 provision {tag}",
        "invalidatedName": f"LIV-192 invalidation {tag}",
        "workspaceName": f"LIV-192 Workspace {tag}",
        **{key: str(uuid.uuid4()) for key in (
            "submitKey", "approveKey", "provisionKey", "alternateProvisionKey",
            "invalidSubmitKey", "invalidApproveKey", "invalidProvisionKey", "workspaceKey",
        )},
    }
    path = Path(tempfile.mkdtemp(prefix="liv192-postman-")) / "PRIVATE.postman_environment.json"
    environment = {
        "name": "LIV-192 local private",
        "_postman_variable_scope": "environment",
        "values": [{"key": key, "value": value, "enabled": True,
                    "type": "secret" if key.endswith("Password") else "default"} for key, value in data.items()],
    }
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, "w", encoding="utf-8") as output:
        json.dump(environment, output, indent=2)
        output.write("\n")
    print(path)


if __name__ == "__main__":
    main()
