"""API-113 live guards, concurrency and explicit local dependency outage checks.

Uses real login and pre-provisioned test resources. Does not seed data or modify grants.
The outages phase stops only configured local S01/S02 containers and restores them.
Evidence contains statuses/counts, never credentials, tokens or response bodies.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
from pathlib import Path
import ssl
import subprocess
import threading
import time
import urllib.error
import urllib.request
import uuid


class LiveChecks:
    def __init__(self, args):
        self.args = args
        data = json.loads(args.environment.read_text(encoding='utf-8-sig'))
        self.env = {v['key']: v['value'] for v in data['values'] if v.get('enabled', True)}
        self.cases = self.env['liveGuardCases']
        self.context = ssl.create_default_context(cafile=str(args.ca_file))
        self.checks = []
        self.findings = []
        self.token = None
        self.run_id = uuid.uuid4().hex[:12]
        self.pg = self.inspect(args.postgres_container, 'postgres')
        self.pg_env = dict(v.split('=', 1) for v in self.pg['Config']['Env'] if '=' in v)

    @staticmethod
    def inspect(name, service):
        result = subprocess.run(['docker', 'inspect', name], capture_output=True, check=True)
        container = json.loads(result.stdout)[0]
        labels = container['Config'].get('Labels', {})
        if labels.get('com.docker.compose.project') != 'livingdocs' or labels.get('com.docker.compose.service') != service:
            raise ValueError('Expected a LivingDocs local Compose service.')
        return container

    def request(self, url, headers=None, raw=None, method='POST', timeout=30):
        request = urllib.request.Request(url, headers=headers or {}, data=raw, method=method)
        try:
            response = urllib.request.urlopen(request, context=self.context, timeout=timeout)
        except urllib.error.HTTPError as error:
            response = error
        with response:
            body = response.read()
            try:
                parsed = json.loads(body)
            except (ValueError, UnicodeDecodeError):
                parsed = {}
            return response.status, parsed, dict(response.headers)

    def login(self):
        status, body, _ = self.request(self.env['gatewayUrl'] + '/api/v1/auth/login',
                                      {'Content-Type': 'application/json'}, json.dumps({
                                          'email': self.env['liveEmail'], 'password': self.env['livePassword']}).encode())
        if status != 200:
            raise RuntimeError('Real S01 login failed with HTTP ' + str(status))
        self.token = body['data']['accessToken']

    def state(self, version):
        version = str(uuid.UUID(version))
        statement = ("select json_build_object('state',v.state,'stage',v.review_stage,'revision',v.revision,"
                     "'receipts',(select count(*) from document.submit_requests r where r.document_version_id=v.document_version_id),"
                     "'audits',(select count(*) from document.document_audits a where a.document_version_id=v.document_version_id)) "
                     "from document.document_versions v where v.document_version_id='" + version + "';")
        result = subprocess.run(['docker', 'exec', '-i', self.args.postgres_container, 'psql', '-X',
                                 '-U', self.pg_env['POSTGRES_USER'], '-d', self.pg_env.get('POSTGRES_DB', 'livingdocs'),
                                 '-At', '-v', 'ON_ERROR_STOP=1'], input=statement.encode(), capture_output=True)
        if result.returncode:
            raise RuntimeError('DB readback failed; raw diagnostic was not printed.')
        return json.loads(result.stdout)

    def record(self, name, passed, **details):
        self.checks.append({'name': name, 'passed': bool(passed), **details})
        self.args.output.parent.mkdir(parents=True, exist_ok=True)
        self.args.output.write_text(json.dumps({'checkedAt': datetime.now(timezone.utc).isoformat(),
                                               'phase': self.args.phase, 'checks': self.checks,
                                               'externalContractFindings': self.findings,
                                               'gatewayAuthenticationProblemContract':
                                                   'GAP' if self.findings else 'NOT_EVALUATED'}, indent=2) + '\n')
        print(name + ': ' + ('PASS' if passed else 'FAIL'), json.dumps(details), flush=True)

    def submit(self, name, overrides=None, raw=b'{}', key=None, revision=0, direct=False):
        version = self.cases[name]['versionId']
        headers = {'Content-Type': 'application/json', 'Authorization': 'Bearer ' + self.token,
                   'If-Match': '"' + version + ':revision-' + str(revision) + '"',
                   'Idempotency-Key': key or ('liv143-live-' + self.run_id + '-' + name),
                   'X-Correlation-ID': 'liv143-guards-' + self.run_id}
        for header, value in (overrides or {}).items():
            if value is None:
                headers.pop(header, None)
            else:
                headers[header] = value
        base = self.env['liveS04Url'] if direct else self.env['gatewayUrl']
        return self.request(base + '/api/v1/document-versions/' + version + '/submit', headers, raw)

    def denial(self, title, case, expected, overrides=None, raw=b'{}', code=None, direct=False):
        before = self.state(self.cases[case]['versionId'])
        status, body, headers = self.submit(case, overrides, raw, direct=direct)
        after = self.state(self.cases[case]['versionId'])
        shape = body.get('status') == status and 'application/problem+json' in headers.get('Content-Type', '')
        if expected == 401 and status == 401 and not direct and not shape:
            self.findings.append({'owner': 'Gateway', 'case': title,
                                  'finding': '401 authentication denial lacks RFC9457 Problem body; domain endpoint is not reached.'})
        ok = (status == expected and before == after
              and (shape or expected == 401 and not direct) and (code is None or body.get('code') == code))
        self.record(title, ok, status=status, code=body.get('code'), dbUnchanged=before == after, problemContractValid=shape)

    def guards(self):
        self.login()
        self.denial('Missing JWT', 'base', 401, {'Authorization': None})
        self.denial('Malformed JWT', 'base', 401, {'Authorization': 'Bearer invalid-local-test'})
        parts = self.token.split('.')
        parts[2] = ('A' if parts[2][0] != 'A' else 'B') + parts[2][1:]
        self.denial('Tampered actual JWT signature', 'base', 401, {'Authorization': 'Bearer ' + '.'.join(parts)})
        self.denial('S04 direct missing JWT', 'base', 401, {'Authorization': None}, direct=True)
        self.denial('S04 direct malformed JWT', 'base', 401, {'Authorization': 'Bearer invalid-local-test'}, direct=True)
        self.denial('S04 direct tampered JWT', 'base', 401, {'Authorization': 'Bearer ' + '.'.join(parts)}, direct=True)
        self.denial('Missing If-Match', 'base', 428, {'If-Match': None})
        self.denial('Malformed If-Match', 'base', 400, {'If-Match': 'invalid'})
        self.denial('Weak If-Match', 'base', 400, {'If-Match': 'W/"etag"'})
        self.denial('Wildcard If-Match', 'base', 400, {'If-Match': '*'})
        other = self.cases['no-evidence']['versionId']
        self.denial('ETag of a different version', 'base', 412, {'If-Match': '"' + other + ':revision-0"'})
        self.denial('Stale revision', 'base', 412, {'If-Match': '"' + self.cases['base']['versionId'] + ':revision-1"'})
        self.denial('Missing idempotency key', 'base', 400, {'Idempotency-Key': None})
        self.denial('Invalid idempotency key', 'base', 400, {'Idempotency-Key': 'bad key'})
        self.denial('Oversized idempotency key', 'base', 400, {'Idempotency-Key': 'x' * 129})
        self.denial('Missing body', 'base', 400, raw=None)
        self.denial('Malformed JSON', 'base', 400, raw=b'{')
        self.denial('Unknown body field', 'base', 400, raw=b'{"unexpected":true}')
        self.denial('Invalid note type', 'base', 400, raw=b'{"note":[]}')
        self.denial('Oversized note', 'base', 400, raw=json.dumps({'note': 'x' * 2001}).encode())
        self.denial('Unsupported Content-Type', 'base', 415, {'Content-Type': 'text/plain'})
        self.denial('Foreign tenant', 'foreign-tenant', 404)
        self.denial('Foreign workspace', 'foreign-workspace', 403)
        self.denial('Ungranted repository scope', 'ungranted-repository', 403)
        self.denial('Missing usable evidence', 'no-evidence', 422, code='SUBMIT_EVIDENCE_REQUIRED')
        self.denial('Missing source config binding', 'no-binding', 422, code='SOURCE_EVIDENCE_INSUFFICIENT')

    def concurrency(self):
        self.login()
        for case, same in [('concurrent-same', True), ('concurrent-different', False)]:
            before = self.state(self.cases[case]['versionId'])
            if before['state'] != 'DRAFT' or before['revision'] != 0:
                self.record(case, False, reason='Fresh unused Draft required; existing data was not reset.')
                continue
            barrier = threading.Barrier(2)

            def send(index):
                barrier.wait(timeout=10)
                return self.submit(case, key='liv143-race-' + self.run_id + '-' + str(0 if same else index))

            with ThreadPoolExecutor(max_workers=2) as pool:
                results = list(pool.map(send, [0, 1]))
            statuses = sorted(r[0] for r in results)
            after = self.state(self.cases[case]['versionId'])
            expected = [200, 200] if same else [200, 412]
            equal = not same or (results[0][1] == results[1][1] and results[0][2].get('ETag') == results[1][2].get('ETag'))
            self.record(case, statuses == expected and equal and after == {
                'state': 'IN_REVIEW', 'stage': 'STAFF_REVIEW', 'revision': 1, 'receipts': 1, 'audits': 1},
                        statuses=statuses, identicalReplay=equal if same else None, db=after)

    def wait_ready(self, service_url):
        deadline = time.monotonic() + 120
        while time.monotonic() < deadline:
            try:
                status, body, _ = self.request(service_url + '/actuator/health', method='GET', timeout=3)
                if status == 200 and body.get('status') == 'UP':
                    return
            except (OSError, TimeoutError):
                pass
            time.sleep(1)
        raise RuntimeError('Dependency did not recover within readiness budget.')

    def outages(self):
        self.login()
        for name, container, service, url, expected in [
            ('outage-s01', self.args.s01_container, 'identity-organization-service', self.env['liveS01Url'], 503),
            ('outage-s02', self.args.s02_container, 'repository-integration-service', self.env['liveS02Url'], 403)]:
            state = self.inspect(container, service)
            if not state['State']['Running']:
                raise RuntimeError('Expected dependency to be running before outage test.')
            before = self.state(self.cases[name]['versionId'])
            try:
                subprocess.run(['docker', 'stop', container], check=True, capture_output=True)
                status, body, _ = self.submit(name)
                self.record(name + ' denies mutation', status == expected and self.state(self.cases[name]['versionId']) == before,
                            status=status, code=body.get('code'), dbUnchanged=self.state(self.cases[name]['versionId']) == before)
            finally:
                subprocess.run(['docker', 'start', container], check=True, capture_output=True)
                print('Restored ' + service + '; waiting for readiness.', flush=True)
                self.wait_ready(url)
            self.login()
            status, body, _ = self.submit(name, key='liv143-recovery-' + self.run_id + '-' + name)
            after = self.state(self.cases[name]['versionId'])
            self.record(name + ' recovery', status == 200 and after['revision'] == 1
                        and after['receipts'] == 1 and after['audits'] == 1,
                        status=status, code=body.get('code'), db=after)

    def recovery(self):
        """Observe effective authority after recovery, then submit once; no mutation retry."""
        self.login()
        probes = []
        deadline = time.monotonic() + 30
        ready = False
        while time.monotonic() < deadline:
            status, body, _ = self.request(self.env['gatewayUrl'] + '/api/v1/users/me/access-context',
                                          {'Authorization': 'Bearer ' + self.token}, method='GET')
            ready = status == 200 and any(
                g['workspaceId'] == self.env['liveWorkspaceId'] and 'DOCUMENT_AUTHOR' in g['permissions']
                and self.env['liveRepositoryId'] in g['repositoryIds']
                for g in body.get('data', {}).get('workspaceGrants', []))
            probes.append({'status': status, 'effectiveAuthorScope': ready})
            if ready:
                break
            time.sleep(1)
        self.record('Effective authority after dependency recovery', ready, probes=probes)
        if not ready:
            return
        name = 'outage-s02'
        before = self.state(self.cases[name]['versionId'])
        if before['state'] != 'DRAFT' or before['revision'] != 0:
            self.record('S02 recovery requires unused Draft', False, db=before)
            return
        status, body, _ = self.submit(name, key='liv143-recovery-once-' + self.run_id)
        after = self.state(self.cases[name]['versionId'])
        self.record('S02 recovery after effective scope restored', status == 200 and after == {
            'state': 'IN_REVIEW', 'stage': 'STAFF_REVIEW', 'revision': 1, 'receipts': 1, 'audits': 1},
                    status=status, code=body.get('code'), db=after)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--environment', type=Path, required=True)
    parser.add_argument('--ca-file', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--phase', choices=['guards', 'concurrency', 'outages', 'recovery'], required=True)
    parser.add_argument('--postgres-container', default='livingdocs-postgres-1')
    parser.add_argument('--s01-container', default='livingdocs-identity-organization-service-1')
    parser.add_argument('--s02-container', default='livingdocs-repository-integration-service-1')
    args = parser.parse_args()
    checks = LiveChecks(args)
    try:
        getattr(checks, args.phase)()
    except Exception as error:
        # Exception text can contain URLs/provider bodies; emit only its class.
        checks.record('Runner execution', False, errorType=type(error).__name__)
    return 0 if checks.checks and all(c['passed'] for c in checks.checks) else 1


if __name__ == '__main__':
    raise SystemExit(main())
