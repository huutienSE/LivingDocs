"""Build the manual Flow 1 collection from the LIV-151 contract collection.

No runtime credentials are embedded in the tracked collection. Import the private
environment produced by run_flow1_s01_s02.py --postman separately.
"""
import json
from pathlib import Path
import uuid

HERE = Path(__file__).resolve().parent
source = json.loads((HERE/'liv151-github-authorization.postman_collection.json').read_text(encoding='utf-8'))
source['info']['_postman_id'] = str(uuid.uuid5(uuid.NAMESPACE_URL, 'livingdocs-flow1-real-postman'))
source['info']['name'] = 'LivingDocs Flow 1 · S01 + GitHub thật'
source['info']['description'] = ('Chạy S01 login và API 046 bằng Postman. Mở browserStart trong Edge để tạo '
    'authorization context và nonce cookie trong cùng trình duyệt, hoàn tất GitHub consent rồi sao chép '
    'contextId ở trang completion vào environment. Chỉ chạy nhóm 4 khi contextId còn hiệu lực. '
    'Sau đó chạy các request kiểm tra và repo grant. '
    'Không đặt client secret, OAuth code hoặc nonce cookie trong Postman.')
source['variable'] = [
    {'key':'baseUrl','value':'http://127.0.0.1:18480'},
    {'key':'workspaceId','value':''}, {'key':'installationId','value':'183597993'},
    {'key':'installationPage','value':'1'}, {'key':'contextId','value':''},
]

def request(name, method, path, *, bearer=None, body=None, tests=None, headers=None):
    head=[{'key':key,'value':value} for key,value in (headers or {}).items()]
    item={'name':name,'request':{'method':method,'url':path,'header':head}}
    if bearer:
        item['request']['auth']={'type':'bearer','bearer':[{'key':'token','value':'{{'+bearer+'}}','type':'string'}]}
    if body is not None:
        item['request']['header'].append({'key':'Content-Type','value':'application/json'})
        item['request']['body']={'mode':'raw','raw':json.dumps(body,ensure_ascii=False),
                                 'options':{'raw':{'language':'json'}}}
    if tests:
        item['event']=[{'listen':'test','script':{'type':'text/javascript','exec':tests}}]
    return item

def response_test(code):
    return [f'pm.test("HTTP {code}", () => pm.response.to.have.status({code}));',
            'pm.test("Không cache", () => pm.expect(pm.response.headers.get("Cache-Control")).to.include("no-store"));']

login=[]
for role in ('lead','owner'):
    login.append(request('Đăng nhập S01 · '+role,'POST','{{baseUrl}}/api/v1/auth/login',
        body={'email':'{{'+role+'Email}}','password':'{{password}}'},
        tests=response_test(200)+['pm.environment.set("'+role+'Jwt", pm.response.json().data.accessToken);',
                                  'if ("'+role+'" === "lead") pm.environment.set("userJwt", pm.response.json().data.accessToken);']))

before=source['item'][0]['item']
browser_diagnostic=before.pop(1)
before[0]['name']='API 046 · quyền bắt buộc trước consent'
before[0]['request']['url']='{{baseUrl}}/api/v1/integrations/github/authorization?workspaceId={{workspaceId}}'
before[0]['request']['auth']['bearer'][0]['value']='{{leadJwt}}'
after=source['item'][1]['item']
for item in after:
    item['request']['auth']['bearer'][0]['value']='{{leadJwt}}'
before[1]['name']='Đọc context sau callback'
before[1]['request']['auth']['bearer'][0]['value']='{{leadJwt}}'

grant_path='{{baseUrl}}/api/v1/tenants/{{tenantId}}/workspaces/{{workspaceId}}/repository-grants'
grant=[request('Yêu cầu repo grant','POST',grant_path,bearer='leadJwt',
    headers={'Idempotency-Key':'{{grantIdempotencyKey}}'},
    body={'workspaceMembershipId':'{{workspaceMembershipId}}',
          'repositoryConnectionId':'{{repositoryConnectionId}}',
          'provenance':'Postman Flow 1 real GitHub demo'},
    tests=response_test(201)+['if (pm.response.code === 201) pm.environment.set("grantId", pm.response.json().data.grantId);']),
    request('Owner xác minh repo grant','POST',grant_path+'/{{grantId}}/verify',
        bearer='ownerJwt',tests=response_test(200)),
    request('Lead xem effective grant · API 038','GET','{{baseUrl}}/api/v1/users/me/access-context',
        bearer='leadJwt',tests=response_test(200))]

source_ops=[]
for workload, operation, path, token_key in (
        ('s03','source:resolve','/internal/v1/source/resolve','s03Jwt'),
        ('s04','source:validate','/internal/v1/source/validate','s04Jwt')):
    source_ops.append(request('S01 cấp JWT '+workload+' · '+operation,'POST',
        '{{s01Url}}/internal/v1/auth/service-tokens',
        headers={'Authorization':'Basic {{'+workload+'WorkloadBasic}}'},
        body={'audience':'livingdocs-s02-internal','operation':operation,'method':'POST','path':path,
              'tenantId':'{{tenantId}}','workspaceId':'{{workspaceId}}',
              'repositoryConnectionId':'{{repositoryConnectionId}}'},
        tests=['pm.test("HTTP 200", () => pm.response.to.have.status(200));',
               'pm.environment.set("'+token_key+'", pm.response.json().data.accessToken);']))
    body={'repositoryConnectionId':'{{repositoryConnectionId}}',
          'targetKind':'TRACKED_BRANCH','targetRef':'refs/heads/main'}
    if workload=='s04':
        body.update(boundHeadSha='{{resolvedSha}}',configRevision='{{configRevision}}')
    source_ops.append(request('S02 '+('resolve SHA GitHub thật' if workload=='s03' else 'validate SHA GitHub thật'),
        'POST','{{s02Url}}'+path,bearer=token_key,body=body,
        tests=['pm.test("HTTP 200", () => pm.response.to.have.status(200));']+
              (['const data=pm.response.json().data;',
                'pm.environment.set("resolvedSha", data.resolvedSha);',
                'pm.environment.set("configRevision", data.configRevision);',
                'pm.test("SHA 40 ký tự", () => pm.expect(data.resolvedSha).to.match(/^[a-f0-9]{40}$/));']
               if workload=='s03' else
               ['pm.test("SHA khớp", () => pm.expect(pm.response.json().data.validatedHeadSha).to.eql(pm.environment.get("resolvedSha")));'])))

context_guard={'listen':'prerequest','script':{'type':'text/javascript','exec':[
    'const contextId = pm.environment.get("contextId");',
    'if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(contextId || "")) {',
    '  console.error("Thiếu contextId: hoàn tất browser consent GitHub và đặt ID từ trang completion vào environment trước khi chạy nhóm này.");',
    '  pm.execution.skipRequest();',
    '}',
]}}

source['item']=[{'name':'1 · Đăng nhập S01','item':login},
                {'name':'2 · Xem quyền trước consent','item':[before[0]]},
                {'name':'3 · Browser consent GitHub','description':
                 'Mở {{browserOrigin}}/postman/github/start trong Edge. Dùng leadEmail/password của private environment. '
                 'Khi GitHub quay lại completion, chép contextId hiển thị vào Postman. '
                 'Lưu ý: certificate self-signed của fixture cần người dùng tự quyết định tin cậy trong browser.',
                 'item':[]},
                {'name':'4 · Kiểm tra sau consent','description':
                 'Cần contextId từ browser completion; context hết hạn sau 15 phút. Nếu thiếu ID, các request được bỏ qua trước khi gửi.',
                 'event':[context_guard],'item':[before[1]]+after},
                {'name':'5 · Repo grant S01','description':
                 'Dùng grantIdempotencyKey cố định trong phiên fixture. Chạy lại cùng payload trả đúng grant đã tạo; '
                 'không sinh yêu cầu grant mới sau khi grant ACTIVE.',
                 'item':grant},
                {'name':'6 · Source SHA GitHub thật','description':
                 'Chạy sau khi owner xác minh repo grant. JWT workload S03/S04 chỉ có hiệu lực ngắn; chạy bốn request liên tiếp. '
                 'Hai source API nội bộ chỉ gọi qua loopback S02, không qua Gateway.',
                 'item':source_ops},
                {'name':'7 · Dọn context','event':[context_guard],'item':source['item'][2]['item']},
                {'name':'Chẩn đoán giao thức · không dùng cho browser consent','description':
                 'Request này tạo cookie trong Postman, không chuyển nonce cookie sang trình duyệt. Chỉ dùng để quan sát API 201.',
                 'item':[browser_diagnostic]}]
for folder in source['item']:
    for item in folder.get('item',[]):
        item['request']['url']=item['request']['url'].replace('https://localhost:8443','{{baseUrl}}')

(HERE/'liv151-real-flow1.postman_collection.json').write_text(
    json.dumps(source,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
