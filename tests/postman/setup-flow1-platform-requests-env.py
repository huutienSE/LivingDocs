#!/usr/bin/env python3
"""Create a private Newman environment for two new local LIV-190 test identities."""

import json
import os
from pathlib import Path
import secrets
import tempfile
import uuid


def main() -> None:
    values = {
        "gatewayUrl": "http://127.0.0.1:8080",
        "emailA": f"liv190-a-{uuid.uuid4()}@example.test",
        "emailB": f"liv190-b-{uuid.uuid4()}@example.test",
        "passwordA": secrets.token_urlsafe(24) + "Aa1!",
        "passwordB": secrets.token_urlsafe(24) + "Aa1!",
        "requestKey": str(uuid.uuid4()),
        "secondKey": str(uuid.uuid4()),
    }
    environment = {
        "name": "LIV-190 local private",
        "_postman_variable_scope": "environment",
        "values": [
            {"key": key, "value": value, "enabled": True,
             "type": "secret" if key.startswith("password") else "default"}
            for key, value in values.items()
        ],
    }
    directory = Path(tempfile.mkdtemp(prefix="liv190-postman-"))
    path = directory / "PRIVATE.postman_environment.json"
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, "w", encoding="utf-8") as output:
        json.dump(environment, output, indent=2)
        output.write("\n")
    print(path)


if __name__ == "__main__":
    main()
