"""API-120 real-service Submit/Review flow and source-failure checks.

Requires existing private credentials and dedicated test versions. No provisioning,
fake authority or SQL writes. The restart phase restarts only local S04.
"""
import argparse
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
import json
from pathlib import Path
import subprocess
import time
import uuid

from test_api113_live_guards import LiveChecks


class StaffFlow(LiveChecks):
    def __init__(self, args):
        super().__init__(args)
        self.tokens = {}
        self.receipt = None

    def record(self, name, passed, **details):
        self.checks.append({'name': name, 'passed': bool(passed), **details})
        self.args.output.parent.mkdir(parents=True, exist_ok=True)
        self.args.output.write_text(json.dumps({'checkedAt': datetime.now(timezone.utc).isoformat(),
                                               'phase': self.args.phase, 'checks': self.checks,
                                               'receipt': self.receipt,
                                               'externalContractFindings': self.findings}, indent=2) + '\n', encoding='utf-8')
        print(name + ': ' + ('PASS' if passed else 'FAIL'), json.dumps(details), flush=True)
        if not passed:
            raise AssertionError(name)

    def login_actors(self):
        for role, email, password in [('developer', 'developerEmail', 'developerPassword'),
                                      ('staff', 'email', 'password')]:
            status, body, _ = self.request(self.env['s01Url'] + '/api/v1/auth/login',
                                          {'Content-Type': 'application/json'}, json.dumps({
                                              'email': self.env[email], 'password': self.env[password]}).encode())
            if status != 200:
                self.record('Actual S01 login ' + role, False, status=status, code=body.get('code'))
            self.tokens[role] = body['data']['accessToken']

    def query(self, statement):
        result = subprocess.run(['docker', 'exec', '-i', self.args.postgres_container, 'psql', '-X',
                                 '-U', self.pg_env['POSTGRES_USER'], '-d', self.pg_env.get('POSTGRES_DB', 'livingdocs'),
                                 '-At', '-v', 'ON_ERROR_STOP=1'], input=statement.encode(), capture_output=True)
        if result.returncode:
            raise RuntimeError('Read-only DB verification failed; raw diagnostic withheld.')
        return json.loads(result.stdout)

    def wait_ready(self, url):
        # Resource-limited local containers can take over two minutes to start.
        deadline = time.monotonic() + 240
        while time.monotonic() < deadline:
            try:
                if self.request(url + '/actuator/health', method='GET', timeout=3)[0] == 200:
                    return
            except (OSError, TimeoutError):
                pass
            time.sleep(1)
        raise RuntimeError('Local S04 did not become ready within 240 seconds.')

    def state(self, version):
        version = str(uuid.UUID(version))
        return self.query("select json_build_object('state',v.state,'stage',v.review_stage,'revision',v.revision,"
                          "'submissions',(select count(*) from document.submit_requests r where r.document_version_id=v.document_version_id),"
                          "'decisions',(select count(*) from document.review_decisions d where d.document_version_id=v.document_version_id),"
                          "'audits',(select count(*) from document.document_audits a where a.document_version_id=v.document_version_id)) "
                          "from document.document_versions v where v.document_version_id='" + version + "';")

    def call(self, case, operation, revision, key, body, role=None, direct=False):
        role = role or ('developer' if operation == 'submit' else 'staff')
        version = self.cases[case]['versionId']
        base = self.env['liveS04Url'] if direct else self.env['s04Url']
        return self.request(base + '/api/v1/document-versions/' + version + '/' + operation,
                            {'Content-Type': 'application/json', 'Authorization': 'Bearer ' + self.tokens[role],
                             'If-Match': '"' + version + ':revision-' + str(revision) + '"',
                             'Idempotency-Key': key, 'X-Correlation-ID': 'liv118-postmerge-live'},
                            json.dumps(body).encode())

    def pass_body(self, case):
        return {'decision': 'PASS', 'evidenceRefs': [self.cases[case]['evidenceId']]}

    def flow(self):
        self.wait_ready(self.env['liveS04Url'])
        self.login_actors()
        version = self.cases['flow']['versionId']
        before = self.state(version)
        fresh = before == {'state': 'DRAFT', 'stage': None, 'revision': 0, 'submissions': 0, 'decisions': 0, 'audits': 0}
        resumed = self.args.resume_submit and before == {'state': 'IN_REVIEW', 'stage': 'STAFF_REVIEW', 'revision': 1, 'submissions': 1, 'decisions': 0, 'audits': 1}
        self.record('Dedicated Draft or explicit recovery after lost Submit response', fresh or resumed, db=before, resumedSubmit=bool(resumed))
        s, b, _ = self.call('flow', 'submit', 0, 'liv118-postmerge-flow-submit', {})
        self.record('Submit to Staff Review', s == 200 and b['data']['reviewStage'] == 'STAFF_REVIEW', status=s, db=self.state(version))
        s, b, _ = self.call('flow', 'staff-decisions', 1, 'liv118-postmerge-flow-return',
                            {'decision': 'RETURN_FOR_REVISION', 'feedback': 'Verify return and resubmit preserve history'})
        self.record('Staff RETURN to same Draft', s == 200 and b['data']['state'] == 'DRAFT' and b['data']['revision'] == 2, status=s)
        s, b, _ = self.call('flow', 'submit', 2, 'liv118-postmerge-flow-resubmit', {})
        self.record('Resubmit to Staff Review', s == 200 and b['data']['revision'] == 3, status=s)
        key = 'liv118-postmerge-flow-pass'
        s, body, headers = self.call('flow', 'staff-decisions', 3, key, self.pass_body('flow'))
        self.receipt = {'body': body, 'etag': headers.get('ETag'), 'revision': 3, 'key': key}
        state = self.state(version)
        expected = {'state': 'IN_REVIEW', 'stage': 'MANAGER_APPROVAL', 'revision': 4, 'submissions': 2, 'decisions': 2, 'audits': 4}
        self.record('Fresh PASS uses real source validation and atomic DB commit', s == 200 and state == expected, status=s, db=state)
        audit = self.query("select metadata->'sourceValidation' from document.document_audits where document_version_id='" + version + "' and action <> 'DOCUMENT_SUBMITTED' and metadata ? 'sourceValidation' order by occurred_at desc limit 1;")
        self.record('Audit contains real S02 receipt', bool(audit['validationId']) and audit['validatedHeadSha'] == self.cases['flow']['sourceSha'], validationId=audit['validationId'], sourceRevision=audit['sourceRevision'])
        s, replay, replay_headers = self.call('flow', 'staff-decisions', 3, key, self.pass_body('flow'))
        self.record('PASS exact replay', s == 200 and replay == body and replay_headers.get('ETag') == headers.get('ETag') and self.state(version) == state, status=s)
        s, b, _ = self.call('flow', 'staff-decisions', 3, key, {'decision': 'RETURN_FOR_REVISION', 'feedback': 'Conflict'})
        self.record('Conflicting decision cannot reuse key', s == 409 and b.get('code') == 'IDEMPOTENCY_CONFLICT' and self.state(version) == state, status=s)
        s, b, _ = self.call('flow', 'staff-decisions', 3, key + '-stale', self.pass_body('flow'))
        self.record('New request with stale ETag rejected', s == 412 and self.state(version) == state, status=s)
        for case in ['source-unavailable', 'stale']:
            s, b, _ = self.call(case, 'submit', 0, 'liv118-postmerge-' + case + '-submit', {})
            self.record('Submit prerequisite ' + case, s == 200, status=s)
        case = 'stale';prior = self.state(self.cases[case]['versionId'])
        s, b, _ = self.call(case, 'staff-decisions', 1, 'liv118-postmerge-stale-pass', self.pass_body(case))
        self.record('Actual stale source rejected after Submit', s == 409 and b.get('code') == 'SOURCE_CHANGED_REVALIDATION_REQUIRED' and self.state(self.cases[case]['versionId']) == prior, status=s, code=b.get('code'))

    def source_failure(self):
        self.wait_ready(self.env['liveS04Url']);self.login_actors()
        case = self.args.source_case;version = self.cases[case]['versionId'];before = self.state(version)
        self.record('Unconsumed Staff Review source-failure prerequisite', before == {'state': 'IN_REVIEW', 'stage': 'STAFF_REVIEW', 'revision': 1, 'submissions': 1, 'decisions': 0, 'audits': 1}, db=before)
        status, context, _ = self.request(self.env['s01Url'] + '/api/v1/users/me/access-context',
                                         {'Authorization': 'Bearer ' + self.tokens['staff']}, method='GET')
        effective = status == 200 and any(self.env['liveRepositoryId'] in g['repositoryIds'] and 'STAFF' in g['roles'] for g in context.get('data', {}).get('workspaceGrants', []))
        self.record('Real effective Staff scope remains available', effective, status=status)
        s, body, _ = self.call(case, 'staff-decisions', 1, 'liv118-postmerge-source-retry', self.pass_body(case), direct=True)
        self.record('Direct S04 source endpoint unreachable after fresh authorization fails closed', s == 503 and body.get('code') == 'SOURCE_VALIDATION_UNAVAILABLE' and self.state(version) == before, status=s, code=body.get('code'), db=self.state(version))

    def recovery(self):
        self.wait_ready(self.env['liveS04Url']);self.login_actors()
        case = self.args.source_case;version = self.cases[case]['versionId']
        s, body, _ = self.call(case, 'staff-decisions', 1, 'liv118-postmerge-source-retry', self.pass_body(case), direct=True)
        state = self.state(version)
        self.record('Restored real source permits same previously failed key', s == 200 and state == {'state': 'IN_REVIEW', 'stage': 'MANAGER_APPROVAL', 'revision': 2, 'submissions': 1, 'decisions': 1, 'audits': 2}, status=s, db=state)

    def restart(self):
        baseline = json.loads(self.args.baseline.read_text(encoding='utf-8'))['receipt']
        container = 'livingdocs-document-governance-service-1';self.inspect(container, 'document-governance-service')
        version = self.cases['flow']['versionId'];before = self.state(version)
        try:
            subprocess.run(['docker', 'restart', container], check=True, capture_output=True)
        finally:
            subprocess.run(['docker', 'start', container], check=True, capture_output=True)
        self.wait_ready(self.env['liveS04Url']);self.login_actors()
        s, body, headers = self.call('flow', 'staff-decisions', baseline['revision'], baseline['key'], self.pass_body('flow'), direct=True)
        self.record('Direct HTTPS S04 state/history and original replay survive restart', s == 200 and body == baseline['body'] and headers.get('ETag') == baseline['etag'] and self.state(version) == before, status=s, db=self.state(version))

    def guards(self):
        """Validate real HTTP denials and RETURN races on three API-created Staff Review versions."""
        self.wait_ready(self.env['liveS04Url']);self.login_actors()
        initial = {'state': 'IN_REVIEW', 'stage': 'STAFF_REVIEW', 'revision': 1,
                   'submissions': 1, 'decisions': 0, 'audits': 2}
        for name in ['guards', 'same-key', 'different-key']:
            self.record('Unused Staff Review prerequisite ' + name,
                        self.state(self.cases[name]['versionId']) == initial)
        version = self.cases['guards']['versionId']
        etag = '"' + version + ':revision-1"'

        def deny(name, expected, code=None, headers=None, raw=None, method='POST', direct=False,
                 role='staff', alternate_version=None, allow_gateway_envelope_gap=False):
            target = alternate_version or version
            before = self.state(version)
            request_headers = {'Authorization': 'Bearer ' + self.tokens[role],
                'Content-Type': 'application/json', 'Accept': 'application/json, application/problem+json',
                'If-Match': '"' + target + ':revision-1"', 'Idempotency-Key': 'liv118-guard-' + uuid.uuid4().hex,
                'X-Correlation-ID': 'liv118-live-guards'}
            for key, value in (headers or {}).items():
                if value is None: request_headers.pop(key, None)
                else: request_headers[key] = value
            base = self.env['liveS04Url'] if direct else self.env['s04Url']
            status, body, response_headers = self.request(base + '/api/v1/document-versions/' + target + '/staff-decisions',
                request_headers, raw if raw is not None else json.dumps(self.pass_body('guards')).encode(), method=method, timeout=40)
            shape = (body.get('status') == status and bool(body.get('code')) and bool(body.get('correlationId'))
                     and 'application/problem+json' in response_headers.get('Content-Type', ''))
            passed = status == expected and (code is None or body.get('code') == code) and self.state(version) == before
            passed = passed and (shape or allow_gateway_envelope_gap and status == 401)
            if allow_gateway_envelope_gap and status == 401 and not shape:
                self.findings.append({'owner': 'Gateway', 'case': name, 'securityBoundary': 'PASS',
                                      'problemEnvelope': 'FAIL', 'finding': '401 denial lacks RFC 9457 Problem body; direct S04 checked separately.'})
            self.record(name, passed, status=status, code=body.get('code'), problemEnvelope=shape,
                        route='direct HTTPS S04' if direct else 'Gateway', databaseUnchanged=self.state(version) == before)

        deny('Anonymous direct S04', 401, 'UNAUTHENTICATED', headers={'Authorization': None}, direct=True)
        deny('Invalid JWT direct S04', 401, 'UNAUTHENTICATED', headers={'Authorization': 'Bearer invalid'}, direct=True)
        deny('Anonymous Gateway authentication boundary', 401, headers={'Authorization': None}, allow_gateway_envelope_gap=True)
        deny('Invalid JWT Gateway authentication boundary', 401, headers={'Authorization': 'Bearer invalid'}, allow_gateway_envelope_gap=True)
        deny('Developer cannot forge Staff headers', 403, 'REVIEW_FORBIDDEN', role='developer',
             headers={'X-Role': 'STAFF', 'X-Permissions': 'DOCUMENT_STAFF_REVIEW'})
        deny('Unknown version', 404, 'DOCUMENT_VERSION_NOT_FOUND', alternate_version=str(uuid.uuid4()))
        deny('Missing If-Match', 428, 'PRECONDITION_REQUIRED', headers={'If-Match': None})
        deny('Weak If-Match', 400, headers={'If-Match': 'W/' + etag})
        deny('If-Match of another version', 412, 'REVISION_CONFLICT', headers={'If-Match': '"' + str(uuid.uuid4()) + ':revision-1"'})
        deny('Stale revision', 412, 'REVISION_CONFLICT', headers={'If-Match': '"' + version + ':revision-0"'})
        deny('Missing idempotency key', 400, 'INVALID_REQUEST', headers={'Idempotency-Key': None})
        deny('Invalid idempotency key', 400, 'INVALID_REQUEST', headers={'Idempotency-Key': 'invalid key'})
        deny('Malformed JSON', 400, 'INVALID_REQUEST', raw=b'{')
        deny('Unsupported decision', 400, 'INVALID_REQUEST', raw=b'{"decision":"REJECT"}')
        deny('Client cannot supply target state', 400, 'INVALID_REQUEST', raw=b'{"decision":"PASS","state":"APPROVED"}')
        deny('Invalid evidence UUID', 400, 'INVALID_REQUEST', raw=b'{"decision":"PASS","evidenceRefs":["invalid"]}')
        deny('PASS without evidence', 422, 'REVIEW_EVIDENCE_REQUIRED', raw=b'{"decision":"PASS"}')
        deny('RETURN without meaningful feedback', 422, 'RETURN_REASON_REQUIRED', raw=b'{"decision":"RETURN_FOR_REVISION","feedback":"  "}')
        deny('Evidence from another real version', 422, 'REVIEW_EVIDENCE_INVALID',
             raw=json.dumps({'decision': 'PASS', 'evidenceRefs': [self.cases['same-key']['evidenceId']]}).encode())
        for name, count, code in [('Duplicate evidence', 2, 'DUPLICATE_EVIDENCE'),
                                   ('Evidence budget exceeded', 101, 'EVIDENCE_LIMIT_EXCEEDED')]:
            deny(name, 422, code, raw=json.dumps({'decision': 'PASS', 'evidenceRefs': [self.cases['guards']['evidenceId']] * count}).encode())
        deny('Unsupported request media', 415, 'UNSUPPORTED_MEDIA_TYPE', headers={'Content-Type': 'text/plain'}, direct=True)
        deny('Unacceptable response media', 406, 'NOT_ACCEPTABLE', headers={'Accept': 'text/plain'}, direct=True)
        deny('Wrong HTTP method', 405, 'METHOD_NOT_ALLOWED', method='GET', direct=True)

        body = {'decision': 'RETURN_FOR_REVISION', 'feedback': 'Live guarded return verification'}
        key = 'liv118-guard-return-' + uuid.uuid4().hex
        status, receipt, receipt_headers = self.call('guards', 'staff-decisions', 1, key, body)
        returned = {'state': 'DRAFT', 'stage': None, 'revision': 2, 'submissions': 1, 'decisions': 1, 'audits': 3}
        self.record('Fresh RETURN commits once', status == 200 and self.state(version) == returned, status=status)
        status, replay, replay_headers = self.call('guards', 'staff-decisions', 1, key, body)
        self.record('RETURN exact replay preserves response and DB', status == 200 and replay == receipt
                    and replay_headers.get('ETag') == receipt_headers.get('ETag') and self.state(version) == returned, status=status)
        deny('Draft cannot receive new Staff decision', 409, 'STATE_TRANSITION_FORBIDDEN',
             headers={'If-Match': '"' + version + ':revision-2"'})
        for case, same_key in [('same-key', True), ('different-key', False)]:
            prefix = 'liv118-race-' + uuid.uuid4().hex
            keys = [prefix, prefix if same_key else prefix + '-other']
            with ThreadPoolExecutor(max_workers=2) as pool:
                results = list(pool.map(lambda request_key: self.call(case, 'staff-decisions', 1, request_key, body), keys))
            statuses = sorted(result[0] for result in results)
            expected = [200, 200] if same_key else [200, 412]
            consistent = not same_key or (results[0][1] == results[1][1] and results[0][2].get('ETag') == results[1][2].get('ETag'))
            state = self.state(self.cases[case]['versionId'])
            self.record('Concurrent RETURN ' + case, statuses == expected and consistent and state == returned,
                        statuses=statuses, db=state)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--environment', type=Path, required=True)
    parser.add_argument('--ca-file', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--baseline', type=Path)
    parser.add_argument('--resume-submit', action='store_true', help='Recover the same Submit key after a lost response; never resets data')
    parser.add_argument('--source-case', default='source-unavailable', help='Dedicated case for source failure/recovery')
    parser.add_argument('--phase', choices=['flow', 'source_failure', 'recovery', 'restart', 'guards'], required=True)
    parser.add_argument('--postgres-container', default='livingdocs-postgres-1')
    args = parser.parse_args()
    protected = [args.environment.resolve()]
    if args.baseline:
        protected.append(args.baseline.resolve())
    if args.output.resolve() in protected:
        parser.error('Output must not overwrite credentials or baseline evidence.')
    if args.phase == 'restart' and not args.baseline:
        parser.error('Restart needs the original flow evidence file via --baseline.')
    flow = StaffFlow(args)
    try:
        getattr(flow, args.phase)()
    except Exception as error:
        # Preserve prior assertions and avoid leaking provider bodies/URLs/token values.
        print('Runner failed: ' + type(error).__name__, flush=True)
        if isinstance(error, RuntimeError):
            print(str(error), flush=True)
        return 1
    return 0 if flow.checks and all(c['passed'] for c in flow.checks) else 1


if __name__ == '__main__':
    raise SystemExit(main())
