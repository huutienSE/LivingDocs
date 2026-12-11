#!/usr/bin/env python3
"""Create a private, fresh LIV-194 Postman environment for the existing livingdocs stack."""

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


def loopback_origin(value):
    candidate = value.rstrip("/")
    url = urlparse(candidate)
    if (url.scheme not in {"http", "https"} or url.hostname not in {"localhost", "127.0.0.1", "::1"}
            or url.username or url.password or url.query or url.fragment or url.path):
        raise argparse.ArgumentTypeError("Expected a loopback HTTP(S) origin")
    return candidate


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--gateway-url", type=loopback_origin, default="http://127.0.0.1:8080")
    parser.add_argument("--origin", type=loopback_origin, default="http://localhost:3000")
    parser.add_argument("--admin-environment", type=Path, help="Reuse credentials from a private Admin environment")
    args = parser.parse_args()

    if args.admin_environment:
        if args.admin_environment.stat().st_mode & 0o077:
            parser.error("Admin environment must be readable only by its owner")
        saved = json.loads(args.admin_environment.read_text(encoding="utf-8"))
        values = {entry["key"]: entry["value"] for entry in saved["values"]}
        email, password = values.get("adminEmail"), values.get("adminPassword")
    else:
        print("Email Platform Admin hiện có: ", file=sys.stderr, end="", flush=True)
        with open("/dev/tty", encoding="utf-8") as terminal:
            email = terminal.readline().strip()
        password = getpass.getpass("Mật khẩu Platform Admin: ")
    if not email or not password:
        parser.error("Platform Admin credentials are required")

    tag = uuid.uuid4().hex[:12]
    data = {
        "gatewayUrl": args.gateway_url,
        "origin": args.origin,
        "adminEmail": email,
        "adminPassword": password,
        "tenantName": f"LIV-194 acceptance {tag}",
        **{f"{actor}Email": f"liv194-{actor.lower()}-{tag}@example.test"
           for actor in ("owner", "member", "temporaryAdmin")},
        **{f"{actor}Password": secrets.token_urlsafe(24) + "Aa1!"
           for actor in ("owner", "member", "temporaryAdmin")},
        **{key: str(uuid.uuid4()) for key in ("submitKey", "decisionKey", "provisionKey")},
    }
    path = Path(tempfile.mkdtemp(prefix="liv194-postman-")) / "PRIVATE.postman_environment.json"
    document = {
        "name": "LIV-194 private",
        "_postman_variable_scope": "environment",
        "values": [{"key": key, "value": value, "enabled": True,
                    "type": "secret" if key.endswith("Password") else "default"} for key, value in data.items()],
    }
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, "w", encoding="utf-8") as output:
        json.dump(document, output, indent=2)
        output.write("\n")
    print(path)


if __name__ == "__main__":
    main()
