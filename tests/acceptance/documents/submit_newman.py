"""Run only the API-113 real-service folder; never provisions or seeds data."""
import argparse
from datetime import datetime, timezone
import json
from pathlib import Path
import shutil
import subprocess
import tempfile

import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from postman.run import suite_file

ROOT = Path(__file__).resolve().parents[3]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--environment', type=Path, required=True)
    parser.add_argument('--ca-file', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--folder', choices=['06 Live Submit', '07 Live Guards'], default='06 Live Submit')
    args = parser.parse_args()
    environment = json.loads(args.environment.read_text(encoding='utf-8-sig'))
    values = {v['key']: v.get('value') for v in environment['values'] if v.get('enabled', True)}
    required = ['gatewayUrl', 'liveEmail', 'livePassword', 'liveTenantId', 'liveWorkspaceId',
                'liveRepositoryId', 'liveVersionId', 'liveHeadSha', 'liveConfigRevision',
                'liveSubmitEtag', 'liveSubmitKey']
    if args.folder == '07 Live Guards':
        required += ['liveS04Url', 'guardBaseVersionId', 'guardNoEvidenceVersionId',
                     'guardNoBindingVersionId', 'guardForeignTenantVersionId',
                     'guardForeignWorkspaceVersionId', 'guardUngrantedRepositoryVersionId']
    expected_count = 27 if args.folder == '07 Live Guards' else 6
    if any(not values.get(key) for key in required) or not args.ca_file.is_file():
        parser.error('Missing private environment values or trusted CA file.')
    npx = shutil.which('npx.cmd') or shutil.which('npx')
    if not npx:
        parser.error('Node.js/npm npx is required.')
    with tempfile.TemporaryDirectory(prefix='liv143-newman-') as directory:
        report = Path(directory) / 'results.json'
        command = [npx, '--yes', 'newman@6.2.3', 'run',
                   str(suite_file("authoring", "Submit")),
                   '--folder', args.folder, '--environment', str(args.environment.resolve()),
                   '--ssl-extra-ca-certs', str(args.ca_file.resolve()), '--timeout-request', '30000',
                   '--timeout', '150000', '--reporters', 'json', '--reporter-json-export', str(report)]
        try:
            result = subprocess.run(command, capture_output=True, timeout=180)
        except subprocess.TimeoutExpired:
            parser.exit(1, 'Newman exceeded its execution budget; raw output was not printed.\n')
        if not report.exists():
            parser.exit(1, 'Newman produced no report; verify runtime/Node/environment. Raw output was not printed.\n')
        run = json.loads(report.read_text(encoding='utf-8-sig'))['run']
        summary = {'checkedAt': datetime.now(timezone.utc).isoformat(), 'exitCode': result.returncode,
                   'folder': args.folder,
                   'stats': run['stats'], 'failureCount': len(run['failures']),
                   'checks': [{'name': e['item']['name'], 'status': e.get('response', {}).get('code'),
                               'assertions': [{'name': a['assertion'], 'passed': not a.get('error')}
                                              for a in e.get('assertions', [])]}
                              for e in run['executions']],
                   'limits': (['Gateway 401 security denial is checked; its missing RFC9457 envelope remains a separate known finding.']
                              if args.folder == '07 Live Guards' else
                              ['Fresh Submit requires an unused Draft/key; reruns may only prove replay.'])
                             + ['No provisioning, SQL, DB readback, restart or full product flow in this runner.']}
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(summary, indent=2) + '\n', encoding='utf-8')
        print(json.dumps(summary, indent=2))
        assertions = run['stats']['assertions']
        return 0 if (result.returncode == 0 and not run['failures'] and len(run['executions']) == expected_count
                     and assertions['total'] >= expected_count and not assertions['pending'] and not assertions['failed']) else 1


if __name__ == '__main__':
    raise SystemExit(main())
