"""Run existing authoring acceptance folders A-C followed by API-120 on real services.

Creates Document/Draft through HTTP, never through SQL. Credentials and exported
environment stay in a temporary private directory; output contains only safe evidence.
"""
import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import shutil
import ssl
import subprocess
import tempfile
import urllib.error
import urllib.request
import uuid


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--environment', type=Path, required=True)
    parser.add_argument('--ca-file', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if args.environment.resolve() == args.output.resolve():
        parser.error('Output must not overwrite the private environment.')
    root = Path(__file__).resolve().parents[1]
    env = json.loads(args.environment.read_text(encoding='utf-8-sig'))
    values = {v['key']: v.get('value', '') for v in env['values'] if v.get('enabled', True)}
    required = ['s01Base', 's02Base', 's04Base', 's01Url', 'tenantId', 'workspaceId',
                'repositoryConnectionId', 'collectionId', 's04WorkloadSecret',
                'developerEmail', 'developerPassword', 'email', 'password']
    if any(not isinstance(values.get(k), str) or not values[k].strip() for k in required):
        parser.error('Private environment is missing required enabled inputs; see the LIV-118 report.')
    npx = shutil.which('npx.cmd') or shutil.which('npx')
    if not npx:
        parser.error('Node.js/npm with npx is required.')
    context = ssl.create_default_context(cafile=str(args.ca_file.resolve(strict=True)))
    request = urllib.request.Request(values['s01Url'] + '/api/v1/auth/login',
        data=json.dumps({'email': values['developerEmail'], 'password': values['developerPassword']}).encode(),
        headers={'Content-Type': 'application/json'}, method='POST')
    with urllib.request.urlopen(request, context=context, timeout=40) as response:
        login = json.load(response)
        values['developerJwt'] = login['data']['accessToken']
    values['authoringStaffPassKey'] = 'liv118-authoring-pass-' + uuid.uuid4().hex
    # Reuse the merged authoring contract/assertions; exclude its unrelated out-of-scope role probe.
    authoring = json.loads((root/'tests/postman/liv164-developer-document-e2e.postman_collection.json').read_text(encoding='utf-8-sig'))
    review = json.loads((root/'tests/postman/liv118-review.postman_collection.json').read_text(encoding='utf-8-sig'))
    extension = next(f for f in review['item'] if f['name'] == '08 Live authoring to Staff PASS')
    authoring['info']['name'] = 'LIV-118 real authoring to Staff PASS'
    authoring['item'] = authoring['item'][:3] + [extension]
    expected = sum(len(folder['item']) for folder in authoring['item'])
    with tempfile.TemporaryDirectory(prefix='livingdocs-api120-authoring-') as directory:
        private = Path(directory)
        collection = private/'collection.json';environment = private/'environment.json'
        report = private/'PRIVATE-report.json';exported = private/'PRIVATE-export.json'
        collection.write_text(json.dumps(authoring, ensure_ascii=False), encoding='utf-8')
        environment.write_text(json.dumps({'values': [{'key': k, 'value': v, 'enabled': True} for k, v in values.items()]}), encoding='utf-8')
        command = [npx, '--yes', 'newman@6.2.3', 'run', str(collection), '-e', str(environment),
            '--bail', 'failure', '--timeout-request', '40000', '--timeout', '240000',
            '--ssl-extra-ca-certs', str(args.ca_file.resolve()), '--reporters', 'json',
            '--reporter-json-export', str(report), '--export-environment', str(exported)]
        process = subprocess.run(command, cwd=root, capture_output=True, timeout=270)
        if not report.exists():
            raise RuntimeError('Newman produced no report; raw credential-bearing output withheld.')
        run = json.loads(report.read_text(encoding='utf-8'))['run']
        safe_keys = ['e2eDocumentId', 'e2eVersionId', 'e2eEvidenceRef', 'resolvedSha',
                     'resolvedConfigRevision', 'authoringStaffPassKey']
        exported_values = json.loads(exported.read_text(encoding='utf-8'))['values'] if exported.exists() else []
        refs = {v['key']: v['value'] for v in exported_values if v['key'] in safe_keys}
        def wire_code(item):
            try:
                stream = item.get('response', {}).get('stream', {})
                body = json.loads(bytes(stream.get('data', [])))
                code = body.get('code')
                return code if isinstance(code, str) and len(code) < 100 and code.replace('_', '').isalnum() else None
            except (ValueError, TypeError):
                return None

        checks = [{'name': item['item']['name'], 'status': item.get('response', {}).get('code'),
                   'code': wire_code(item), 'responseTimeMs': item.get('response', {}).get('responseTime'),
                   'assertions': [{'name': a.get('assertion'), 'passed': not a.get('error')}
                                  for a in item.get('assertions', [])]} for item in run['executions']]
        # Retain business JSON for review, never login/token responses or auth headers.
        for execution, check in zip(run['executions'], checks):
            url = execution.get('request', {}).get('url', {})
            path = url.get('path', []) if isinstance(url, dict) else []
            if path and path[-1] == 'staff-decisions':
                check['requestBody'] = execution['request'].get('body', {}).get('raw')
                check['responseBody'] = json.loads(bytes(execution['response']['stream']['data']).decode('utf-8'))
        complete = (len(checks) == expected and run['stats']['assertions']['total'] >= expected
                    and not run['stats']['assertions']['pending'] and not run['failures'])
        summary = {'checkedAt': datetime.now(timezone.utc).isoformat(), 'scope': 'Local real authoring API-100/105/107/108/113 to Staff API-120; no SQL-created Document/Version/Evidence',
            'newmanVersion': '6.2.3', 'expectedRequests': expected, 'requests': run['stats']['requests'],
            'assertions': run['stats']['assertions'], 'failureCount': len(run['failures']),
            'exitCode': process.returncode, 'complete': complete, 'checks': checks, 'resources': refs,
            'limits': ['Existing collection/repository/grants/GitHub App are prerequisites.',
                       'No FE, Manager/Publish, atomic cross-service revocation or production SLA acceptance.',
                       'Gateway local response budget must cover the downstream chain; record its actual value separately.']}
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(summary, ensure_ascii=False, indent=2)+'\n', encoding='utf-8')
        print(json.dumps(summary, ensure_ascii=True, indent=2))
        return process.returncode or (0 if complete else 1)


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except (OSError, ValueError, KeyError, subprocess.TimeoutExpired, RuntimeError):
        raise SystemExit('Authoring runner failed; inspect private configuration/reachability. Sensitive diagnostics withheld.')
