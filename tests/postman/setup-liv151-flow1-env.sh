#!/usr/bin/env bash
set -euo pipefail

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$script_dir/../.."
umask 077

if command -v python3 >/dev/null 2>&1; then
  python_bin=python3
elif command -v python >/dev/null 2>&1; then
  python_bin=python
else
  printf 'Python is required to prepare the local Postman environment.\n' >&2
  exit 2
fi

"$python_bin" - "$@" <<'PY'
import argparse
import json
import os
from pathlib import Path
import socket
from urllib.parse import urlsplit
import uuid

parser = argparse.ArgumentParser(description='Prepare a complete local LIV-151 Flow1 Postman environment')
parser.add_argument('--session', type=Path, help='Path to a running fixture postman-session.json')
parser.add_argument('--context-id', help='Context ID shown on the browser completion page')
args = parser.parse_args()

target = (Path.cwd() / 'backend/repository-integration-service/target').resolve()
if args.session:
    manifests = [args.session.resolve()]
else:
    manifests = sorted(target.glob('livingdocs_liv151_flow1_*/postman-session.json'),
                       key=lambda path: path.stat().st_mtime, reverse=True)
    manifests = [path for path in manifests if not (path.parent / 'STOP').exists()]
if not manifests:
    raise SystemExit('No running LIV-151 Postman fixture found. Start run_flow1_s01_s02.py --postman first.')

manifest_path = manifests[0]
if not manifest_path.is_relative_to(target):
    raise SystemExit('Session manifest must be inside the LIV-151 target directory')
manifest = json.loads(manifest_path.read_text(encoding='utf-8'))
if manifest.get('status') != 'READY':
    raise SystemExit('LIV-151 Postman fixture is not ready')
gateway = urlsplit(manifest['gateway'])
if gateway.scheme != 'http' or gateway.hostname not in ('127.0.0.1', 'localhost') or gateway.port != 18480:
    raise SystemExit('Unexpected Gateway URL in fixture manifest')
try:
    with socket.create_connection((gateway.hostname, gateway.port), timeout=1):
        pass
except OSError:
    raise SystemExit('LIV-151 fixture is stopped. Start run_flow1_s01_s02.py --postman before importing.') from None
source = Path(manifest['environmentPath']).resolve()
if not source.is_relative_to(target) or source.name != 'PRIVATE.postman_environment.json':
    raise SystemExit('Unexpected private environment path in fixture manifest')
environment = json.loads(source.read_text(encoding='utf-8'))
values = environment.get('values', [])
if not any(item.get('key') == 'grantIdempotencyKey' for item in values):
    values.append({'key': 'grantIdempotencyKey',
                   'value': str(uuid.uuid5(uuid.NAMESPACE_URL, manifest['database'] + '/grant')),
                   'type': 'default', 'enabled': True})
keys = [item.get('key') for item in values]
required = {
    'baseUrl', 's01Url', 's02Url', 'browserOrigin', 'tenantId', 'workspaceId',
    'repositoryConnectionId', 'workspaceMembershipId', 'installationId',
    'installationPage', 'leadEmail', 'ownerEmail', 'password', 'contextId',
    'grantIdempotencyKey', 'userJwt', 'leadJwt', 'ownerJwt', 'resolvedSha', 'configRevision', 'grantId',
    's03WorkloadBasic', 's04WorkloadBasic',
}
if len(keys) != len(set(keys)) or not required.issubset(keys):
    raise SystemExit('Fixture environment is incomplete or has duplicate variables')

if args.context_id:
    try:
        context_id = str(uuid.UUID(args.context_id))
    except ValueError:
        raise SystemExit('context-id must be a UUID') from None
    next(item for item in values if item['key'] == 'contextId')['value'] = context_id

output_dir = target / 'liv151-postman-import'
output_dir.mkdir(exist_ok=True)
output = output_dir / 'PRIVATE.postman_environment.json'
descriptor = os.open(output, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
with os.fdopen(descriptor, 'w', encoding='utf-8') as stream:
    json.dump(environment, stream, ensure_ascii=False, indent=2)
    stream.write('\n')

print('Postman collection: ' + str((Path.cwd() / 'tests/postman/liv151-real-flow1.postman_collection.json').resolve()))
print('Private Postman environment: ' + str(output))
print('Context ID: ' + ('ready' if next(item for item in values if item['key'] == 'contextId')['value'] else 'set it after browser consent'))
print('Import both files into Postman. Keep environment values local; do not Share or Persist them.')
PY
