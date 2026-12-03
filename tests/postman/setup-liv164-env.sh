#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.."
umask 077

if command -v python3 >/dev/null 2>&1; then
  python_bin=python3
else
  python_bin=python
fi

"$python_bin" - <<'PY'
import json
import os
from pathlib import Path
from tempfile import mkdtemp
from uuid import UUID

collection = Path('tests/postman/liv164-developer-document-e2e.postman_collection.json')
variables = json.loads(collection.read_text(encoding='utf-8'))['variable']
values = {item['key']: item['value'] for item in variables}

for key, env in {
    's01Base': 'LIV164_S01_BASE_URL',
    's02Base': 'LIV164_S02_BASE_URL',
    's04Base': 'LIV164_GATEWAY_BASE_URL',
}.items():
    values[key] = (os.getenv(env) or values[key]).rstrip('/')

for key, env in {
    'tenantId': 'LIV164_TENANT_ID',
    'workspaceId': 'LIV164_WORKSPACE_ID',
    'repositoryConnectionId': 'LIV164_REPOSITORY_CONNECTION_ID',
    'collectionId': 'LIV164_COLLECTION_ID',
}.items():
    supplied = os.getenv(env, '').strip()
    if supplied:
        try:
            values[key] = str(UUID(supplied))
        except ValueError:
            raise SystemExit(f'{env} must contain a valid UUID.') from None

sensitive = {'developerJwt', 'outOfScopeDeveloperJwt', 's04WorkloadSecret'}
environment = {
    'name': 'LIV-164 Local S04 E2E',
    'values': [
        {'key': key, 'value': '' if key in sensitive else value,
         'type': 'secret' if key in sensitive else 'default', 'enabled': True}
        for key, value in values.items()
    ],
    '_postman_variable_scope': 'environment',
}
output_root = Path('backend/document-governance-service/target')
output_root.mkdir(parents=True, exist_ok=True)
output_dir = Path(mkdtemp(prefix='liv164-postman-', dir=output_root))
output = output_dir / 'PRIVATE.postman_environment.json'
output.write_text(json.dumps(environment, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')

print(f'Postman collection: {collection.resolve()}')
print(f'Postman environment: {output.resolve()}')
print('Fill developerJwt, outOfScopeDeveloperJwt and s04WorkloadSecret locally before running.')
PY
