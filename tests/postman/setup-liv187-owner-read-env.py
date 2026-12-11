#!/usr/bin/env python3
"""Create a private Postman environment for LIV-187 against a local test tenant."""

import getpass
import json
import os
from pathlib import Path
import re
import secrets
import tempfile
import uuid


def required(prompt: str) -> str:
    value = input(prompt).strip()
    if not value:
        raise SystemExit(f"Missing {prompt}")
    return value


owner_email = required("Active Tenant Owner email: ")
tenant_id = required("Test Tenant UUID: ")
workspace_id = required("Test Workspace UUID: ")
owner_password = getpass.getpass("Owner password (hidden): ")
if not owner_password or not re.fullmatch(r"[^@\s]+@[^@\s]+", owner_email):
    raise SystemExit("Owner email/password is invalid")
try:
    tenant_id, workspace_id = str(uuid.UUID(tenant_id)), str(uuid.UUID(workspace_id))
except ValueError as exc:
    raise SystemExit("Tenant and Workspace IDs must be UUIDs") from exc

values = {
    "gatewayUrl": "http://127.0.0.1:8080",
    "tenantId": tenant_id,
    "workspaceId": workspace_id,
    "ownerEmail": owner_email,
    "ownerPassword": owner_password,
    "strangerEmail": f"liv187-{uuid.uuid4()}@example.test",
    "strangerPassword": secrets.token_urlsafe(24) + "Aa1!",
}
document = {
    "name": "LIV-187 owner read models local test",
    "values": [{"key": key, "value": value, "type": "default", "enabled": True}
               for key, value in values.items()],
    "_postman_variable_scope": "environment",
}
directory = Path(tempfile.mkdtemp(prefix="liv187-postman-"))
os.chmod(directory, 0o700)
path = directory / "liv187.postman_environment.json"
path.write_text(json.dumps(document, indent=2) + "\n", encoding="utf-8")
os.chmod(path, 0o600)
print(f"Private Postman environment: {path}")
print("Use only an isolated local test Tenant. Create a new environment for each run.")
