#!/usr/bin/env bash
set -euo pipefail

# Prepare a disposable local test Identity; this script never writes to PostgreSQL.
gateway_base="${GATEWAY_BASE_URL:-http://127.0.0.1:8080}"
case "${gateway_base%/}" in
  http://127.0.0.1:8080|http://localhost:8080) ;;
  *) printf 'Only the local Gateway on port 8080 is allowed.\n' >&2; exit 2 ;;
esac

owner_email="${LIV163_OWNER_EMAIL:-}"
tenant_id="${LIV163_TENANT_ID:-}"
owner_password="${LIV163_OWNER_PASSWORD:-}"
[[ -n "$owner_email" ]] || read -r -p 'Active Tenant Owner email: ' owner_email
[[ -n "$tenant_id" ]] || read -r -p 'Tenant UUID: ' tenant_id
if [[ -z "$owner_password" ]]; then
  read -r -s -p 'Tenant Owner password: ' owner_password
  printf '\n'
fi
uuid_regex='^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$'
if [[ "$owner_email" != *@* || ! "$tenant_id" =~ $uuid_regex || -z "$owner_password" ]]; then
  printf 'Owner email, password and Tenant UUID are required.\n' >&2
  exit 2
fi

umask 077
recipient_email="liv163-$(uuidgen | tr '[:upper:]' '[:lower:]')@example.test"
recipient_password="$(openssl rand -hex 24)"
workspace_key="$(uuidgen | tr '[:upper:]' '[:lower:]')"
environment_dir="$(mktemp -d "${TMPDIR:-/tmp}/liv163-pr4-postman.XXXXXX")"
environment_file="$environment_dir/liv163-pr4.postman_environment.json"

LIV163_PRIVATE_OWNER_PASSWORD="$owner_password" \
LIV163_PRIVATE_RECIPIENT_PASSWORD="$recipient_password" \
python3 - "$environment_file" "${gateway_base%/}" "$tenant_id" \
  "$owner_email" "$recipient_email" "$workspace_key" <<'PY'
import json
import os
import sys
from pathlib import Path

path, gateway, tenant, owner, recipient, workspace_key = sys.argv[1:]
values = {
    "gatewayUrl": gateway,
    "tenantId": tenant,
    "ownerEmail": owner,
    "ownerPassword": os.environ["LIV163_PRIVATE_OWNER_PASSWORD"],
    "recipientEmail": recipient,
    "recipientPassword": os.environ["LIV163_PRIVATE_RECIPIENT_PASSWORD"],
    "workspaceKey": workspace_key,
}
document = {
    "name": "LIV-163 local onboarding",
    "values": [{"key": key, "value": value, "type": "default", "enabled": True}
               for key, value in values.items()],
    "_postman_variable_scope": "environment",
}
Path(path).write_text(json.dumps(document, indent=2) + "\n")
PY
unset -v owner_password recipient_password
chmod 600 "$environment_file"

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
printf 'Postman collection: %s/liv163-onboarding-admin.postman_collection.json\n' "$script_dir"
printf 'Private Postman environment: %s\n' "$environment_file"
printf 'Run the Local onboarding flow folder only against this dedicated test Tenant.\n'
