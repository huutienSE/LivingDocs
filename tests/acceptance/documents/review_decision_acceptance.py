"""Create isolated API-120 guard inputs via real authoring HTTP; no SQL fixtures.

Use the existing private Staff integration environment. Output excludes credentials.
Runs the shared API-120 denial/concurrency suite on newly created versions.
"""
import argparse
import json
from pathlib import Path
import tempfile
import subprocess
import shutil
from types import SimpleNamespace
from review_queue_live import LiveQueue
from review_decision_live import StaffFlow

import sys
sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from postman.run import suite_file


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--environment', type=Path, required=True)
    p.add_argument('--ca-file', type=Path, required=True)
    p.add_argument('--output', type=Path, required=True)
    a = p.parse_args()
    if a.output.resolve() == a.environment.resolve():
        p.error('Output must not overwrite private input')
    v = {x['key']: x['value'] for x in json.loads(a.environment.read_text(encoding='utf-8-sig'))['values'] if x.get('enabled', True)}
    q = LiveQueue(v, a.ca_file, a.output.with_suffix('.preparation.json'))
    q.developer = q.login('developer')
    cases = {}
    for name in ['guards', 'same-key', 'different-key', 'happy']:
        key = q.run_id + '-' + name
        doc = q.mutation('/api/v1/workspaces/' + v['workspaceId'] + '/documents', q.developer,
            {'title': 'API-120 acceptance ' + key, 'collectionId': v['collectionId'],
             'repositoryConnectionId': v['repositoryConnectionId']}, 201, key)
        draft = q.mutation('/api/v1/documents/' + doc['documentId'] + '/versions', q.developer,
            {'content': '# Staff decision acceptance\n\nReal API-created content.', 'contentFormat': 'MARKDOWN',
             'targetKind': 'TRACKED_BRANCH', 'targetRef': v['targetRef'], 'sourceRelationship': 'CODE_RELATED'}, 201, key + '-draft')
        ver = draft['versionId']
        q.report['resources'].append(draft)
        s, b, _ = q.request(v['gatewayUrl'], '/api/v1/document-versions/' + ver + '/evidence', q.developer)
        q.check('Real authored evidence ' + name, s == 200 and bool(b.get('data', {}).get('evidence')))
        cases[name] = {'versionId': ver, 'evidenceId': b['data']['evidence'][0]['ref']}
        q.mutation('/api/v1/document-versions/' + ver + '/submit', q.developer, {}, 200, key + '-submit', 0)
    values = dict(v, s01Url=v['s01Base'], s04Url=v['gatewayUrl'], liveS04Url=v['directS04Url'],
                  email=v['staffEmail'], password=v['staffPassword'], liveGuardCases=cases)
    with tempfile.TemporaryDirectory(prefix='api120-private-') as d:
        env = Path(d) / 'PRIVATE.json'
        env.write_text(json.dumps({'values': [{'key': k, 'value': val} for k, val in values.items()]}), encoding='utf-8')
        f = StaffFlow(SimpleNamespace(environment=env, ca_file=a.ca_file, output=a.output,
            postgres_container=v['postgresContainer'], phase='guards'))
        f.login_actors()
        before = f.state(cases['guards']['versionId'])
        nv = dict(directS04Url=v['directS04Url'], staffJwt=f.tokens['staff'], developerJwt=f.tokens['developer'],
                  versionId=cases['guards']['versionId'], runKey=q.run_id)
        ne = Path(d) / 'newman-private.json'
        ne.write_text(json.dumps({'values': [{'key': k, 'value': val} for k, val in nv.items()]}), encoding='utf-8')
        raw = Path(d) / 'raw-private.json'
        result = subprocess.run([shutil.which('npx.cmd') or 'npx', '--yes', 'newman@6.2.3', 'run',
            str(suite_file("review", "Review live negatives")), '-e', str(ne),
            '--ssl-extra-ca-certs', str(a.ca_file), '--timeout-request', '40000', '--reporters', 'json',
            '--reporter-json-export', str(raw)], capture_output=True, timeout=180)
        run = json.loads(raw.read_text(encoding='utf-8'))['run']
        evidence = {'requests': run['stats']['requests'], 'assertions': run['stats']['assertions'],
            'failureCount': len(run['failures']), 'checks': []}
        for x in run['executions']:
            response = json.loads(bytes(x['response']['stream']['data']).decode())
            evidence['checks'].append({'name': x['item']['name'], 'status': x['response']['code'],
                'requestBody': x['request'].get('body', {}).get('raw'), 'responseBody': response,
                'assertions': [{'name': c['assertion'], 'passed': not c.get('error')} for c in x.get('assertions', [])]})
        evidence['databaseUnchanged'] = before == f.state(cases['guards']['versionId'])
        a.output.with_suffix('.newman.json').write_text(json.dumps(evidence, indent=2), encoding='utf-8')
        complete = (len(run['executions']) == 9 and run['stats']['assertions']['total'] == 27
                    and not run['stats']['assertions']['pending'])
        if result.returncode or run['failures'] or not complete or not evidence['databaseUnchanged']:
            raise AssertionError('Newman negative acceptance failed; see sanitized evidence')
        f.guards()
        q.staff = f.tokens['staff']
        version = cases['happy']['versionId']
        f.record('Submitted version appears in real Staff queue', version in q.items())
        s, context, _ = q.request(v['gatewayUrl'], '/api/v1/document-versions/' + version + '/review-context', q.staff)
        f.record('Real Staff context available before decision', s == 200 and bool(context.get('data')), status=s)
        status, body, _ = f.call('happy', 'staff-decisions', 1, q.run_id + '-return',
            {'decision': 'RETURN_FOR_REVISION', 'feedback': 'Acceptance: revise authored content'})
        f.record('RETURN removes version from queue', status == 200 and body['data']['state'] == 'DRAFT'
                 and version not in q.items(), status=status)
        status, _, _ = f.call('happy', 'submit', 2, q.run_id + '-resubmit', {})
        f.record('Resubmit reappears in queue', status == 200 and version in q.items(), status=status)
        key = q.run_id + '-pass'
        status, receipt, headers = f.call('happy', 'staff-decisions', 3, key, f.pass_body('happy'))
        f.record('Fresh PASS reaches Manager Approval and leaves queue', status == 200
            and receipt['data']['state'] == 'IN_REVIEW' and receipt['data']['reviewStage'] == 'MANAGER_APPROVAL'
            and receipt['data']['revision'] == 4 and version not in q.items(), status=status)
        before = f.state(version)
        status, replay, rh = f.call('happy', 'staff-decisions', 3, key, f.pass_body('happy'))
        f.record('PASS exact replay preserves JSON ETag and DB', status == 200 and replay == receipt
            and rh.get('ETag') == headers.get('ETag') and f.state(version) == before, status=status)
        s, history, _ = q.request(v['gatewayUrl'], '/api/v1/document-versions/' + version + '/review-history', q.staff)
        f.record('Review history readable after PASS', s == 200 and bool(history.get('data')), status=s)
        q.report['happyDecision'] = {'requestBody': f.pass_body('happy'), 'responseBody': receipt,
                                   'etag': headers.get('ETag'), 'database': before}
    q.report['dbReadback'] = q.state()
    q.save()


if __name__ == '__main__':
    main()
