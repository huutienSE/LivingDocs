from collections import defaultdict
import json
from pathlib import Path
import sys
import yaml

ROOT = Path(__file__).resolve().parents[1]
INVENTORY = ROOT / 'contracts/openapi/sprint3-route-inventory.json'
GATEWAY = ROOT / 'infrastructure/api-gateway/src/main/resources/application.yaml'
SPECS = ROOT / 'contracts/openapi'
SERVICE_PREFIX = {'S01': 's01', 'S02': 's02', 'S03': 's03', 'S04': 's04'}
BLOCKED = set()


def fail(message):
    raise SystemExit('FAIL LIV-133: ' + message)

def read_yaml(path):
    with path.open(encoding='utf-8') as stream:
        return yaml.safe_load(stream)

def validate_register_contract(inventory):
    spec = read_yaml(SPECS / 's01-identity.yaml')
    operation = spec['paths']['/api/v1/auth/register']['post']
    row = next(row for row in inventory if row['apiId'] == 'API-001')
    if row['method'] != 'POST' or row['path'] != '/api/v1/auth/register':
        fail('API-001 inventory method/path sai.')
    if operation.get('x-contract-state') != row['state'] or row['state'] not in {'IN_PROGRESS', 'IMPLEMENTED'}:
        fail('API-001 state không khớp inventory.')
    schemas = spec['components']['schemas']
    response = operation['responses']['201']['content']['application/json']['schema']
    if response != {'$ref': '#/components/schemas/RegisterApiResponse'}:
        fail('API-001 201 phải dùng RegisterApiResponse, không dùng CandidateObject.')
    envelope = schemas['RegisterApiResponse']['allOf']
    if envelope[0] != {'$ref': '#/components/schemas/ApiResponseBase'}:
        fail('API-001 thiếu ApiResponseBase.')
    base = schemas['ApiResponseBase']
    data = envelope[1]
    if not {'code', 'message'} <= set(base.get('required', [])) or 'data' not in data.get('required', []):
        fail('API-001 201 thiếu required code/message/data.')
    if data['properties']['data'] != {'$ref': '#/components/schemas/RegisterResponse'}:
        fail('API-001 data sai type.')
    register_response = schemas['RegisterResponse']
    if register_response.get('required') != ['identityId'] or register_response['properties']['identityId'] != {'type': 'string', 'format': 'uuid'}:
        fail('API-001 identityId phải là UUID bắt buộc.')
    request = operation['requestBody']['content']['application/json']['schema']
    if request != {'$ref': '#/components/schemas/RegisterRequest'}:
        fail('API-001 request schema sai.')
    request_schema = schemas['RegisterRequest']
    if set(request_schema.get('required', [])) != {'email', 'password'}:
        fail('API-001 thiếu email/password bắt buộc.')
    if request_schema['properties']['email'].get('maxLength') != 320:
        fail('API-001 email maxLength sai.')
    password = request_schema['properties']['password']
    if password.get('minLength') != 12 or password.get('maxLength') != 64:
        fail('API-001 password length sai.')
    problem = spec['components']['responses']['Problem']['content'].get('application/problem+json', {})
    if problem.get('schema') != {'$ref': '#/components/schemas/Problem'}:
        fail('API-001 error Content-Type/schema sai.')
    for status in ('400', '409', '415', '500'):
        error_response = operation['responses'].get(status)
        if error_response == {'$ref': '#/components/responses/Problem'}:
            continue
        if not isinstance(error_response, dict):
            fail(f'API-001 {status} phải dùng RFC 9457 Problem.')
        content = error_response.get('content')
        if not isinstance(content, dict) or set(content) != {'application/problem+json'}:
            fail(f'API-001 {status} phải dùng application/problem+json.')
        media_type = content['application/problem+json']
        if not isinstance(media_type, dict) or media_type.get('schema') != {'$ref': '#/components/schemas/Problem'}:
            fail(f'API-001 {status} phải dùng RFC 9457 Problem schema.')

def validate_login_contract(inventory):
    spec = read_yaml(SPECS / 's01-identity.yaml')
    operation = spec['paths']['/api/v1/auth/login']['post']
    row = next(row for row in inventory if row['apiId'] == 'API-002')
    if row['state'] != operation.get('x-contract-state') or row['state'] not in {'IN_PROGRESS', 'IMPLEMENTED'}:
        fail('API-002 state không khớp inventory.')
    if operation['responses']['200']['content']['application/json']['schema'] != {'$ref': '#/components/schemas/LoginApiResponse'}:
        fail('API-002 200 phải dùng SuccessResponse<LoginResponse>.')
    schemas = spec['components']['schemas']
    data = schemas['LoginApiResponse']['allOf'][1]
    if data['properties']['data'] != {'$ref': '#/components/schemas/AccessTokenView'}:
        fail('API-002 data sai type.')
    if set(schemas['AccessTokenView'].get('required', [])) != {'accessToken', 'tokenType', 'expiresIn'}:
        fail('API-002 thiếu access-token-only fields.')
    if operation['responses']['200']['headers']['Cache-Control']['schema'].get('enum') != ['no-store']:
        fail('API-002 thiếu Cache-Control no-store.')
    if set(operation['responses']) != {'200', '400', '401', '403', '415', '429', '500', '503'}:
        fail('API-002 HTTP status không khớp contract.')
    expected_codes = {
        '400': 'INVALID_REQUEST', '401': 'INVALID_CREDENTIALS',
        '403': 'SESSION_ORIGIN_DENIED', '415': 'UNSUPPORTED_MEDIA_TYPE', '429': 'LOGIN_RATE_LIMITED',
        '500': 'INTERNAL_ERROR', '503': 'LOGIN_SECURITY_UNAVAILABLE',
    }
    for status, code in expected_codes.items():
        response = operation['responses'][status]
        if response.get('headers', {}).get('Cache-Control', {}).get('schema', {}).get('enum') != ['no-store']:
            fail(f'API-002 {status} thiếu Cache-Control no-store.')
        content = response.get('content', {})
        if set(content) != {'application/problem+json'}:
            fail(f'API-002 {status} phải dùng application/problem+json.')
        problem = content['application/problem+json']
        if problem.get('schema') != {'$ref': '#/components/schemas/Problem'}:
            fail(f'API-002 {status} phải dùng RFC 9457 Problem schema.')
        example = problem.get('example', {})
        if example.get('status') != int(status) or example.get('code') != code:
            fail(f'API-002 {status} example sai status/code.')
    if 'Retry-After' not in operation['responses']['429'].get('headers', {}):
        fail('API-002 429 thiếu Retry-After.')
    if {'refreshToken', 'refreshCookie', 'sessionCookie'} & set(schemas['AccessTokenView'].get('properties', {})):
        fail('API-002 không được trả refresh secret trong JSON.')
    for api_id, path, status in (('API-003', '/api/v1/auth/logout', '204'),
                                 ('API-004', '/api/v1/auth/refresh', '200')):
        candidate = spec['paths'][path]['post']
        row = next(item for item in inventory if item['apiId'] == api_id)
        if row['state'] != 'IMPLEMENTED' or candidate['x-contract-state'] != 'IMPLEMENTED' or not row['gatewayEnabled']:
            fail(f'{api_id} phải đồng bộ implemented và Gateway.')
        if candidate.get('security') != [{'refreshCookie': []}] or status not in candidate['responses']:
            fail(f'{api_id} thiếu cookie security hoặc success status.')
        headers = {item['name'] for item in candidate.get('parameters', []) if item['in'] == 'header' and item.get('required')}
        if headers != {'Origin', 'X-CSRF-Token'}:
            fail(f'{api_id} thiếu Origin/CSRF bắt buộc.')

def validate_access_context_contract(inventory):
    spec = read_yaml(SPECS / 's01-identity.yaml')
    operation = spec['paths']['/api/v1/users/me/access-context']['get']
    row = next(row for row in inventory if row['apiId'] == 'API-038')
    if row['state'] != operation.get('x-contract-state') or row['state'] not in {'IN_PROGRESS', 'IMPLEMENTED'}:
        fail('API-038 state không khớp inventory.')
    if operation['responses']['200']['content']['application/json']['schema'] != {'$ref': '#/components/schemas/AccessContextApiResponse'}:
        fail('API-038 200 phải dùng AccessContextApiResponse.')
    if operation['responses']['200']['headers']['Cache-Control']['schema'].get('enum') != ['no-store']:
        fail('API-038 thiếu Cache-Control no-store.')
    if set(operation['responses']) != {'200', '401', '403', '500'}:
        fail('API-038 status không khớp contract.')
    schemas = spec['components']['schemas']
    envelope = schemas['AccessContextApiResponse']['allOf']
    if envelope[0] != {'$ref': '#/components/schemas/ApiResponseBase'} or envelope[1]['properties']['data'] != {'$ref': '#/components/schemas/AccessContextView'}:
        fail('API-038 wrapper/data schema sai.')
    data = schemas['AccessContextView']
    required = {'identityId', 'email', 'tenantId', 'tenantName', 'authzRevision', 'evaluatedAt',
                'tenantRoles', 'tenantPermissions', 'workspaceGrants'}
    if (set(data.get('required', [])) != required
            or not data['properties']['tenantId'].get('nullable')
            or not data['properties']['tenantName'].get('nullable')):
        fail('API-038 required/nullable sai.')
    platform = schemas['PlatformAuthority']
    if (data['properties'].get('platformAuthority') != {'$ref': '#/components/schemas/PlatformAuthority'}
            or not platform.get('nullable')
            or set(platform['required']) != {'roles', 'permissions', 'authzRevision'}):
        fail('API-038 thiếu projection Platform độc lập và nullable.')
    grants = schemas['WorkspaceAccessGrant']
    if set(grants.get('required', [])) != {
            'workspaceId', 'workspaceName', 'workspaceMembershipId',
            'roles', 'permissions', 'repositoryIds'}:
        fail('API-038 workspace grant thiếu scope fields.')
    if operation.get('security') != [{'bearerAuth': []}]:
        fail('API-038 thiếu bearerAuth.')
    for status in ('401', '403', '500'):
        error = operation['responses'][status]
        if error != {'$ref': '#/components/responses/Problem'}:
            fail(f'API-038 {status} phải dùng Problem response.')

def validate_user_account_contract(inventory):
    spec = read_yaml(SPECS / 's01-identity.yaml')
    schemas = spec['components']['schemas']
    rows = {row['apiId']: row for row in inventory}
    root = '/api/v1/users/me'
    expected = [
        ('API-007', 'GET', root, 'get', 'UserProfileApiResponse', {'200', '401', '403', '500'}),
        ('API-008', 'PATCH', root, 'patch', 'UserProfileApiResponse', {'200', '400', '401', '403', '415', '500'}),
        ('API-009', 'GET', root + '/notification-preferences', 'get',
         'NotificationPreferencesApiResponse', {'200', '401', '403', '500'}),
        ('API-010', 'PATCH', root + '/notification-preferences', 'patch',
         'NotificationPreferencesApiResponse', {'200', '400', '401', '403', '415', '500'}),
    ]
    for api_id, method, path, verb, response_name, statuses in expected:
        row = rows.get(api_id)
        operation = spec['paths'].get(path, {}).get(verb)
        if (row is None or operation is None or row['service'] != 'S01'
                or row['method'] != method or row['path'] != path
                or row['state'] != 'IMPLEMENTED' or not row['gatewayEnabled']
                or operation.get('x-api-id') != api_id
                or operation.get('x-contract-state') != row['state']
                or operation.get('x-gateway-exposure') != 'public'
                or operation.get('security') != [{'bearerAuth': []}]):
            fail(f'{api_id} OpenAPI/inventory/security parity mismatch.')
        if set(operation.get('responses', {})) != statuses:
            fail(f'{api_id} HTTP statuses do not match the approved contract.')
        success = operation['responses']['200']
        if (success.get('content', {}).get('application/json', {}).get('schema')
                != {'$ref': f"#/components/schemas/{response_name}"}
                or success.get('headers', {}).get('Cache-Control', {}).get('schema', {}).get('enum') != ['no-store']):
            fail(f'{api_id} success envelope or Cache-Control no-store is missing.')
        for status in statuses - {'200'}:
            if operation['responses'][status] != {'$ref': '#/components/responses/Problem'}:
                fail(f'{api_id} {status} must use RFC 9457 Problem.')
        data_name = 'UserProfileResponse' if api_id in {'API-007', 'API-008'} else 'NotificationPreferencesView'
        wrapper = schemas[response_name].get('allOf', [])
        if (len(wrapper) != 2
                or wrapper[0] != {'$ref': '#/components/schemas/ApiResponseBase'}
                or wrapper[1].get('properties', {}).get('data') != {'$ref': f'#/components/schemas/{data_name}'}):
            fail(f'{api_id} success response must wrap the approved data schema in ApiResponseBase.')

    profile = schemas['UserProfileResponse']
    if (set(profile.get('required', [])) != {'identityId', 'email', 'displayName', 'activeTenantId'}
            or profile['properties']['identityId'] != {'type': 'string', 'format': 'uuid'}
            or not profile['properties']['displayName'].get('nullable')
            or not profile['properties']['activeTenantId'].get('nullable')
            or schemas['UserProfileApiResponse']['allOf'][1]['properties']['data']
            != {'$ref': '#/components/schemas/UserProfileResponse'}):
        fail('API-007/008 UserProfileResponse schema does not match the frontend contract.')
    profile_patch = schemas['UserProfilePatch']
    if (profile_patch.get('additionalProperties') is not False
            or set(profile_patch.get('required', [])) != {'displayName'}
            or profile_patch['properties']['displayName'].get('maxLength') != 120):
        fail('API-008 profile patch must strictly accept only required displayName up to 120 characters.')

    prefs = schemas['NotificationPreferencesView']
    if set(prefs.get('required', [])) != {'inAppEnabled', 'emailEnabled', 'digestFrequency', 'events'}:
        fail('API-009/010 notification preference response fields are incomplete.')
    if prefs['properties']['digestFrequency'].get('enum') != ['IMMEDIATE', 'DAILY', 'WEEKLY', 'NONE']:
        fail('API-009/010 digestFrequency enum does not match the approved values.')
    event_names = {'driftDetected', 'reviewRequested', 'approvalDecided', 'invitationReceived'}
    events = schemas['NotificationPreferencesEvents']
    event_patch = schemas['NotificationPreferencesEventsPatch']
    if (set(events.get('required', [])) != event_names
            or set(events.get('properties', {})) != event_names
            or events.get('additionalProperties') is not False
            or set(event_patch.get('properties', {})) != event_names
            or event_patch.get('additionalProperties') is not False
            or event_patch.get('minProperties') != 1):
        fail('API-009/010 notification events schemas do not match the approved fields.')
    patch = schemas['NotificationPreferencesPatch']
    if (patch.get('additionalProperties') is not False or patch.get('minProperties') != 1
            or set(patch.get('properties', {})) != {'inAppEnabled', 'emailEnabled', 'digestFrequency', 'events'}):
        fail('API-010 patch must be non-empty and reject unknown properties.')
    for name in ('inAppEnabled', 'emailEnabled'):
        if patch['properties'][name] != {'type': 'boolean'}:
            fail(f'API-010 {name} must be a boolean.')
    if patch['properties']['events'] != {'$ref': '#/components/schemas/NotificationPreferencesEventsPatch'}:
        fail('API-010 events patch schema is incorrect.')
    if patch['properties']['digestFrequency'].get('enum') != ['IMMEDIATE', 'DAILY', 'WEEKLY', 'NONE']:
        fail('API-010 digestFrequency patch enum does not match the approved values.')

def validate_platform_provisioning_contract(inventory):
    spec = read_yaml(SPECS / 's01-identity.yaml')
    by_id = {row['apiId']: row for row in inventory}
    root = '/api/v1/platform/tenant-provisioning-requests'
    for api_id, method, path in (
            ('API-013', 'get', root), ('API-014', 'post', root + '/{requestId}/decisions'),
            ('API-015', 'post', '/api/v1/platform/tenants')):
        operation = spec['paths'][path][method]
        row = by_id[api_id]
        if (operation['x-api-id'] != api_id or operation['security'] != [{'bearerAuth': []}]
                or operation['x-contract-state'] != 'IMPLEMENTED' or row['state'] != 'IMPLEMENTED'
                or row['path'] != path or row['method'] != method.upper() or not row['gatewayEnabled']):
            fail(f'{api_id} contract, Gateway hoặc security không đồng bộ.')
    decision = spec['paths'][root + '/{requestId}/decisions']['post']
    if not any(p['name'] == 'Idempotency-Key' and p['required'] and p['schema']['format'] == 'uuid'
               for p in decision['parameters']) or '409' not in decision['responses']:
        fail('API-014 thiếu Idempotency-Key UUID hoặc conflict contract.')
    provision = spec['paths']['/api/v1/platform/tenants']['post']
    if (not any(p['name'] == 'Idempotency-Key' and p['required'] and p['schema']['format'] == 'uuid'
                for p in provision['parameters'])
            or not {'200', '201', '409'}.issubset(provision['responses'])):
        fail('API-015 thiếu Idempotency-Key hoặc provisioning outcome contract.')
    status_filter = next(p for p in spec['paths'][root]['get']['parameters'] if p['name'] == 'status')
    if 'INVALIDATED' not in status_filter['schema']['enum']:
        fail('API-013 thiếu bộ lọc INVALIDATED.')

def validate_platform_administration_contract(inventory):
    spec = read_yaml(SPECS / 's01-identity.yaml')
    rows = {row['apiId']: row for row in inventory}
    for number in range(173, 182):
        api_id = f'API-{number}'
        row = rows[api_id]
        operation = spec['paths'][row['path']][row['method'].lower()]
        if (row['service'] != 'S01' or row['state'] != 'IMPLEMENTED' or not row['gatewayEnabled']
                or operation['x-api-id'] != api_id or not operation.get('x-platform-permission')
                or operation['security'] != [{'bearerAuth': []}]
                or operation['responses']['200']['headers']['Cache-Control']['schema']['enum'] != ['no-store']):
            fail(f'{api_id} platform contract or exposure mismatch.')
        if row['method'] == 'PUT' and ('requestBody' not in operation or '409' not in operation['responses']):
            fail(f'{api_id} missing lifecycle request or conflict contract.')

def validate_oauth_login_contract(inventory):
    spec = read_yaml(SPECS / 's01-identity.yaml')
    for api_id, method, path in [
        ('API-005', 'get', '/api/v1/auth/github/start'),
        ('API-006', 'get', '/api/v1/auth/github/callback'),
        ('OAuthComplete', 'post', '/api/v1/auth/oauth/complete'),
        ('OAuthGoogleStart', 'get', '/api/v1/auth/google/start'),
        ('OAuthGoogleCallback', 'get', '/api/v1/auth/google/callback'),
    ]:
        row = next(r for r in inventory if r['apiId'] == api_id)
        operation = spec['paths'][path][method]
        if not row['gatewayEnabled'] or row['state'] != operation['x-contract-state'] or row['state'] not in {'IN_PROGRESS', 'IMPLEMENTED'}:
            fail('OAuth login contract/inventory mismatch: ' + api_id)
    for provider in ('github', 'google'):
        start = spec['paths'][f'/api/v1/auth/{provider}/start']['get']
        if start['responses']['200']['content']['application/json']['schema'].get('$ref') != '#/components/schemas/OAuthStartApiResponse':
            fail(f'{provider} start must return a typed authorization URL, not a token.')
        callback = spec['paths'][f'/api/v1/auth/{provider}/callback']['get']
        if '303' not in callback['responses'] or '200' in callback['responses'] or 'Location' not in callback['responses']['303'].get('headers', {}):
            fail(f'{provider} callback must redirect to fixed frontend completion.')
    for row in inventory:
        if row['apiId'].startswith('OAuth') and row['apiId'] not in {'OAuthComplete', 'OAuthGoogleStart', 'OAuthGoogleCallback'} and row['gatewayEnabled']:
            fail('Unapproved provider/link helpers must not become public with OAuth login.')


def validate_github_webhook_contract(inventory):
    spec = read_yaml(SPECS / 's02-repository.yaml')
    operation = spec['paths']['/integrations/github/webhooks']['post']
    row = next(row for row in inventory if row['apiId'] == 'API-068')
    if row['method'] != 'POST' or row['path'] != '/integrations/github/webhooks' or not row['gatewayEnabled']:
        fail('API-068 inventory method/path/gatewayEnabled sai.')
    if row['state'] != operation.get('x-contract-state') or row['state'] != 'IMPLEMENTED':
        fail('API-068 state phải là IMPLEMENTED và khớp inventory.')
    resp202 = operation['responses'].get('202', {}).get('content', {}).get('application/json', {}).get('schema')
    if resp202 != {'$ref': '#/components/schemas/WebhookDeliveryResponse'}:
        fail('API-068 202 phải dùng WebhookDeliveryResponse.')
    schema = spec['components']['schemas']['WebhookDeliveryResponse']
    if set(schema.get('required', [])) != {'deliveryId', 'outcome', 'acceptedCount'}:
        fail('API-068 WebhookDeliveryResponse thiếu required fields.')
    for status in ('400', '401', '405', '413', '415', '503'):
        err = operation['responses'].get(status)
        if err == {'$ref': '#/components/responses/Problem'}:
            continue
        content = err.get('content') if isinstance(err, dict) else None
        if not isinstance(content, dict) or set(content) != {'application/problem+json'}:
            fail(f'API-068 {status} phải dùng application/problem+json.')


def main():
    inventory = json.loads(INVENTORY.read_text(encoding='utf-8'))
    if len(inventory) < 60:
        fail('Danh mục operation bị cắt giảm bất thường (<60).')
    ids = [row['apiId'] for row in inventory]
    if len(ids) != len(set(ids)):
        fail('Trùng API ID trong inventory.')

    expected = {}
    for row in inventory:
        key = row['method'], row['path']
        if row['gatewayEnabled']:
            if row['apiId'] in BLOCKED or row['path'].startswith('/internal/') or row['service'] == 'S05':
                fail('API nhạy cảm/internal không được public: ' + str(row))
            if key in expected:
                fail('Trùng allowlist method+path trong inventory: ' + str(key))
            expected[key] = row['service']

    conf = read_yaml(GATEWAY)
    routes = conf['spring']['cloud']['gateway']['server']['webflux']['routes']
    actual = {}
    for route in routes:
        rid = route['id']
        predicates = route['predicates']
        method_predicates = [p[7:] for p in predicates if p.startswith('Method=')]
        path_predicates = [p[5:] for p in predicates if p.startswith('Path=')]
        if len(method_predicates) != 1 or len(path_predicates) != 1:
            fail(f'{rid}: cần đúng 1 Method và 1 Path predicate.')
        methods = method_predicates[0].split(',')
        if len(methods) != 1:
            fail(f'{rid}: không nhóm nhiều Method vì có thể mở route ngoài ý muốn.')
        method = methods[0].strip()
        route_service = next((s for s, prefix in SERVICE_PREFIX.items() if rid.startswith(prefix + '-')), None)
        if route_service is None:
            fail(f'{rid}: route thiếu service prefix xác định.')
        for path in path_predicates[0].split(','):
            path = path.strip()
            if '**' in path or '/internal/' in path or path.startswith('/actuator') or path.startswith('/v3/api-docs') or path.startswith('/swagger-ui'):
                fail(f'{rid}: wildcard hoặc endpoint nội bộ không hợp lệ: {path}')
            if (method, path) in actual:
                fail(f'{rid}: method+path được route trùng: {method} {path}')
            actual[(method, path)] = route_service

    missing = set(expected) - set(actual)
    extra = set(actual) - set(expected)
    mismatch = {k: (expected[k], actual[k]) for k in set(expected) & set(actual) if expected[k] != actual[k]}
    if missing or extra or mismatch:
        fail('Routes không khớp inventory:\n'
             f'  Thiếu: {sorted(missing)}\n  Thừa: {sorted(extra)}\n  Sai service: {mismatch}')

    # OpenAPI candidates must match inventory by path/method; API-120 deliberately
    # lives in the separate authoritative PR LIV-118 file, not duplicated here.
    described = {}
    for file in sorted(SPECS.glob('s0*.yaml')):
        spec = read_yaml(file)
        if not isinstance(spec, dict) or spec.get('openapi') != '3.0.3':
            fail(f'Invalid OpenAPI 3.0.3 header in {file}')
        for path, methods in spec['paths'].items():
            for method, operation in methods.items():
                if method.lower() not in {'get', 'post', 'put', 'patch', 'delete'}:
                    continue
                key = (method.upper(), path)
                api_id = operation.get('x-api-id')
                if api_id == 'S05-HEALTH':
                    continue
                if not api_id:
                    # PR LIV-118 standalone S04 spec is authoritative for API-120.
                    if file.name == 's04-document-review.yaml' and key == ('POST', '/api/v1/document-versions/{versionId}/staff-decisions'):
                        continue
                    fail(f'{file}: thiếu x-api-id cho {key}')
                if api_id not in ids and operation.get('x-contract-state') == 'IN_PROGRESS':
                    continue
                if api_id not in ids:
                    fail(f'{file}: {api_id} không thuộc inventory')
                if key in described:
                    fail(f'Method+path mô tả trùng tại {file}: {key}')
                described[key] = api_id
    unrepresented = {tuple((r['method'],r['path'])) for r in inventory if r['apiId'] != 'API-120'} - set(described)
    if unrepresented:
        fail('Thiếu operations trong spec: '+str(sorted(unrepresented)))
    validate_register_contract(inventory)
    validate_login_contract(inventory)
    validate_user_account_contract(inventory)
    validate_access_context_contract(inventory)
    validate_platform_provisioning_contract(inventory)
    validate_platform_administration_contract(inventory)
    validate_oauth_login_contract(inventory)
    validate_github_webhook_contract(inventory)
    # Static contract checks; real domain E2E is tracked separately.
    cors_source = (ROOT / 'infrastructure/api-gateway/src/main/java/com/livingdocs/gateway/config/GatewayCorsConfig.java').read_text(encoding='utf-8')
    for required in ('"If-Match"', '"Idempotency-Key"', '"ETag"', 'cors.setAllowCredentials(false)'):
        if required not in cors_source:
            fail('Gateway CORS thiếu/rộng hơn security baseline: ' + required)
    if 'S03_SERVICE_URI' not in conf['spring']['cloud']['gateway']['server']['webflux']['routes'][0]['uri'] and not any('S03_SERVICE_URI' in x['uri'] for x in routes):
        fail('Gateway thiếu URI route cho S03')
    compose = read_yaml(ROOT / 'infrastructure/docker/compose.yaml')
    if compose['services']['api-gateway']['environment'].get('S03_SERVICE_URI') != 'http://source-intelligence-service:8083':
        fail('Docker Compose Gateway chưa khai báo S03 service DNS.')
    print(f'PASS: {len(inventory)} catalogued APIs; {len(actual)} exact Gateway method+path entries; {len(routes)} route groups; no internal exposure.')
    print('NOTE: STATIC validation only; domain JWT/E2E is not verified.')


if __name__ == '__main__':
    main()
