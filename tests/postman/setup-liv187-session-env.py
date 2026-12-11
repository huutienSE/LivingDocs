#!/usr/bin/env python3
"""Create one private, fresh Postman environment for LIV-187 PR-B.

Only synthetic test identities are generated. No existing owner credential is needed.
The resulting file is outside Git and must not be shared or committed.
"""

import argparse
import json
import os
from pathlib import Path
import secrets
import tempfile
import uuid


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ci", action="store_true", help="Print only the environment path")
    parser.add_argument("--gateway", default="http://127.0.0.1:8080")
    parser.add_argument("--origin", default="http://127.0.0.1:8080")
    args = parser.parse_args()

    if args.gateway != "http://127.0.0.1:8080" or args.origin != "http://127.0.0.1:8080":
        parser.error("This local test fixture only permits the loopback Gateway and matching Origin")

    values = {
        "gatewayUrl": args.gateway,
        "origin": args.origin,
        "email": f"liv187-session-{uuid.uuid4()}@example.test",
        "password": secrets.token_urlsafe(24) + "Aa1!",
    }
    document = {
        "name": "LIV-187 PR-B private session acceptance",
        "values": [{"key": key, "value": value, "type": "default", "enabled": True}
                   for key, value in values.items()],
        "_postman_variable_scope": "environment",
    }
    directory = Path(tempfile.mkdtemp(prefix="liv187-session-postman-"))
    os.chmod(directory, 0o700)
    path = directory / "liv187-session.postman_environment.json"
    path.write_text(json.dumps(document, indent=2) + "\n", encoding="utf-8")
    os.chmod(path, 0o600)
    if args.ci:
        print(path)
    else:
        print(f"Private Postman environment: {path}")
        print("Create a NEW environment for Postman GUI and another NEW one for Newman.")


if __name__ == "__main__":
    main()
