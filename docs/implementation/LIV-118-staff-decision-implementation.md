# LIV-118 — API-120 Staff Decision

Cập nhật **04/12/2026, UTC+7**. Nhánh `feature/LIV-118-s04-review-state-persistence`.
Baseline hiện tại `8a35aef`, đã nhận nền Staff của PR #50. Các kết quả trước đó
ghi riêng theo baseline `faf5383` / develop `0624260` (PR #48).

API-120 đã có code và kiểm chứng local với Gateway, S01, S02, GitHub và PostgreSQL thật. Kết quả phục vụ review API-120; QA/Owner nghiệm thu riêng.

## Nghiệm thu API-120 sau tích hợp nền Staff

Baseline `8a35aef` nhận nền PR #50; lượt kiểm chứng ngày 04/12/2026 dưới đây
bổ sung cho các kết quả lịch sử, không thay chúng bằng kết luận PASS toàn hệ thống.
Đối chiếu lại Jira LIV-118 (reporter TIỀN HUỲNH PHẠM HỮU, cập nhật task
08/11/2026, đọc qua Atlassian ngày 04/12), Master Decision trong repository và
contract S01/S02/S04. Jira yêu cầu PASS/RETURN có guard, state/audit đúng sau
restart và từ chối mutation sai. Chưa phát hiện thiếu code/field contract chặn
luồng Staff có repository; không sửa Master Decision hoặc mở contract repository-free.

| Kiểm chứng mới | Kết quả |
| --- | --- |
| Regression S04 | 265 tests, 0 failure/error/skip; BUILD SUCCESS lúc 15:52:11 UTC+7. Không phải 265 test riêng API-120 |
| Live API-120 và liên kết queue/context/history | 39 checks đạt; bao gồm 32 guards/RETURN/replay/race và 7 kiểm tra luồng qua API-115/116/121 |
| Newman authoring thật | 19 requests / 21 assertions, 0 failure/pending; API-100/105/107/108/113 → PASS/replay → API-106 |
| Newman bad case riêng | 9 requests / 27 assertions, 0 failure/pending; kiểm status, code, correlationId, Problem media và DB không đổi |
| Restart S04 | PASS/replay giữ nguyên JSON/ETag; MANAGER_APPROVAL revision 4, 2 submissions, 2 decisions, 5 version audits; giới hạn 0,5 CPU/512 MiB giữ nguyên |

Luồng live mới: tạo Document/Draft bằng HTTP → Submit → xuất hiện trong queue →
đọc context → RETURN về cùng Draft và rời queue → resubmit xuất hiện lại → PASS
qua source validation thật, chuyển MANAGER_APPROVAL và rời queue → đọc history →
replay trước/sau restart không ghi trùng. Dữ liệu riêng được tạo qua API thật;
không INSERT/UPDATE fixture hoặc đặt VERIFIED bằng SQL. Hai identity Developer/Staff
đăng nhập S01 thật, dùng repository connection/GitHub App hiện hữu.

Bad cases: JWT thiếu/sai, Developer giả Staff header, version không tồn tại,
If-Match thiếu/yếu/sai version/stale, key thiếu/sai, JSON/decision/state giả,
evidence sai UUID/khác version/trùng/vượt hạn mức/thiếu, RETURN thiếu lý do,
405/406/415, decision mới trên Draft. Race RETURN cùng key trả 200/200 cùng
receipt; khác key trả 200/412, mỗi version chỉ thêm một decision/audit.

Bổ sung assertion component/DB cho RETURN khi source dependency không khả dụng
(chạy lại ReviewApiIntegrationTest: 33 tests, 0 failure/error/skip, BUILD SUCCESS
lúc 15:59:07 UTC+7):
không gọi source validator, replay giữ nguyên body/ETag và không ghi trùng decision.
Các kiểm thử source receipt sai/hết hạn, fresh DENY/unavailable, scope/RLS và
rollback vẫn là controlled component tests; không gán thành live S01/S02.

Lượt authoring đầu trên container trước rebuild trả 503 SOURCE_VALIDATION_UNAVAILABLE;
không tính PASS. S02 API-070 được probe độc lập trả 200 SOURCE_VALIDATED/PASS/CURRENT;
sau build/deploy JAR nhánh hiện tại, authoring mới đạt 19/21. Chưa kết luận nguyên
nhân 503 từ quan sát này. Lượt đầu collection negative dùng body rỗng nên bị
validation chặn trước guard; đã sửa payload và chạy lại đủ 9/27, không cộng kết quả lỗi.

**Giới hạn nghiệm thu:** Gateway 401 vẫn thiếu Problem body; direct S04 đúng.
Chưa tiêm lại source stale/outage hoặc revoke role/grant live trong lượt này;
evidence các lượt trước và component được giữ riêng. Không bảo đảm revoke atomic
xuyên service, không nghiệm thu Manager/Publish/FE hoặc SLA production từ Staff slice.
Không có thay đổi production Java cần thiết qua lượt rà soát này.

Evidence chi tiết nằm trong `postPr50Acceptance` của [manifest LIV-118](LIV-118-test-evidence.json),
có request/response JSON nghiệp vụ đã loại credential; login/JWT và header Authorization
không được xuất. Không cộng assertion Newman và runner thành số testcase độc lập.

Chạy từ repository root, dùng environment private cùng cấu trúc Staff integration:

```powershell
python scripts/test_api120_acceptance.py --environment <PRIVATE.environment.json> --ca-file <ca.crt> --output <acceptance.json>
python scripts/run_api120_authoring_newman.py --environment <PRIVATE-authoring.environment.json> --ca-file <ca.crt> --output <authoring.json>
```

Runner acceptance tạo dữ liệu mới mỗi lần; collection
`tests/postman/liv118-review-live-negative.postman_collection.json` chạy trên version
STAFF_REVIEW mới, không chạy lại với version đã RETURN/PASS. Lượt restart được
ghi riêng trong manifest, không tự chạy bởi runner acceptance.

## Phạm vi đã triển khai

`POST /api/v1/document-versions/{versionId}/staff-decisions`:

| Phần | Hành vi |
| --- | --- |
| Authentication | Verify User JWT S01; API-038 lấy identity, tenant, effective workspace/repository grants; yêu cầu STAFF + DOCUMENT_STAFF_REVIEW |
| Fresh authorization | API-039 qua Service JWT riêng S04 cho PASS, RETURN và exact replay; kiểm action, scope, decision và thời gian |
| PASS | STAFF_REVIEW → MANAGER_APPROVAL khi state/evidence hợp lệ và S02 API-070 xác nhận source hiện hành |
| RETURN_FOR_REVISION | Cùng version về DRAFT, bắt buộc feedback; không gọi source validation mới |
| Concurrency/idempotency | Strong If-Match: thiếu 428, stale 412; key khác payload 409; exact replay trả body/ETag đã lưu, không ghi trùng |
| Persistence | JPA/Flyway/RLS; khóa và kiểm lại scope/version; state, decision, response snapshot, audit cùng transaction |
| Source adapter | S02SourceReviewValidator dùng repository/target/ref/SHA/config canonical; Service JWT source:validate; không tin binding từ client |

```text
Gateway/User JWT → API-038 → scope S04 → fresh API-039
→ đọc state/revision/evidence/binding → đóng transaction
→ S01 cấp Service JWT → S02 API-070 → GitHub
→ transaction ghi: khóa, kiểm lại snapshot và hạn receipt
→ commit state + decision + snapshot + audit
```

Receipt phải đúng scope/binding/SHA/config, loại SOURCE_VALIDATED, PASS/CURRENT, validationId và thời hạn. HTTP source nằm ngoài transaction. Binding/revision đổi trong lúc chờ trả 412; receipt sai/hết hạn hoặc dependency lỗi không ghi mutation. Exact replay vẫn kiểm authority hiện hành, không lấy source receipt mới.

| Kết quả source | API-120 |
| --- | --- |
| STALE_SHA / CONFIG_CHANGED / CONNECTION_INACTIVE / UNKNOWN_REF / UNKNOWN_CONNECTION | 409 SOURCE_CHANGED_REVALIDATION_REQUIRED |
| Không kết nối, timeout, 5xx, service identity bị từ chối, receipt sai/malformed/hết hạn | 503 SOURCE_VALIDATION_UNAVAILABLE |

## Kiểm chứng theo baseline

| Lượt chạy | Kết quả và phạm vi |
| --- | --- |
| Full regression trên faf5383 | 265 tests, 0 failure/error/skip; BUILD SUCCESS, 04/12/2026 08:54:03 UTC+7; target/liv118-develop-0624260-verify.log. Đây là suite toàn S04, không phải 265 test riêng API-120 |
| Review regression chạy lại | 75 tests, 0 failure/error/skip; BUILD SUCCESS, 04/12/2026 10:16:03 UTC+7; target/liv118-review-coverage-20261204.log. Bao gồm API/DB, transition, migration/restart, API-038/039 và source adapter/receipt |
| Authoring thật → Staff PASS trên faf5383 | Newman 19 requests / 21 assertions, 0 failure/pending; hoàn tất 04/12/2026 09:41:47 UTC+7. API-100 → API-105 → API-107 → API-108 → API-113 → API-120 PASS/replay → API-106 |
| Live guards trên runtime faf5383 | 32 checks đạt assertion của runner: 3 prerequisite, 25 denial, RETURN/replay và 2 race. Riêng Gateway 401 chỉ đạt authentication denial; Problem envelope FAIL ở anonymous/invalid JWT, không tính contract toàn tuyến PASS |
| Slice trước merge fbead5e | 17 live checks và Newman folder 07 (7/7): RETURN/resubmit/PASS, stale source, source-hop 503 không mutate, recovery cùng key và replay sau restart. Chưa chạy lại toàn bộ failure slice này trên faf5383 |

Version của lượt authoring đi đến MANAGER_APPROVAL/revision 3, có 2 content revisions,
1 creation receipt, 1 draft receipt, 1 submission, 1 decision, 1 evidence và 4 version
audits / 5 document audits. Receipt API-070 đúng SHA/config; replay không ghi trùng.
Ba version live guards cũng được API-100/105/113 tạo, không SQL chèn Document/Version/
Evidence hoặc đặt grant VERIFIED. Sau RETURN/race, mỗi version DRAFT/revision 2,
1 decision và 3 version audits (Draft + Submit + Review).

S01/S02/GitHub dùng thật, Developer/Staff là hai identity riêng. Collection, connection,
grant và GitHub App hiện hữu là điều kiện đầu vào; App key chỉ mount read-only ở S02.
Các lượt không hoàn chỉnh và lỗi expectation của runner được giữ riêng trong manifest,
không cộng kết quả từng phần để công bố flow PASS. Component tests dùng PostgreSQL
thật cùng controlled JWT/HTTP authority, không phải live S01/S02/GitHub.

## Ma trận happy/bad case API-120 trước tích hợp nền Staff

Ma trận dưới mô tả baseline faf5383 và slice trước đó. Kết quả bổ sung tại
8a35aef nằm ở mục nghiệm thu phía trên; không diễn giải các dòng “lượt mới”
trong ma trận lịch sử thành lượt chạy sau PR #50.

| Nhóm | Component/DB | Tích hợp thật đã chạy |
| --- | --- | --- |
| PASS current source, receipt/audit, RETURN, replay | PASS | PASS; PASS/replay và RETURN/replay có trên runtime mới |
| Missing/invalid JWT | PASS; thêm wrong signature/issuer/audience/expired | Direct S04 401 đúng Problem; Gateway 401 chặn đúng nhưng thiếu Problem body |
| Role/permission cùng grant, tenant/workspace/repository, membership, forged claims | PASS | Developer + header Staff giả bị 403; cross-tenant/wrong-repo/inactive membership chưa chạy live trong lượt mới |
| Fresh API-039 DENY/unavailable, credential sai, replay sau revoke | PASS, không mutation | Chưa tạo tình huống revoke/API-039 outage live trong lượt mới; không dùng auth denial trước fresh làm bằng chứng fresh DENY |
| If-Match thiếu/yếu/sai version/stale; key thiếu/sai/conflict | PASS | 428/400/412 đúng; tag hợp lệ của version khác trả 412, không phải malformed 400; conflict có evidence authoring/slice trước |
| JSON/decision/state giả, evidence UUID/foreign/duplicate/limit, PASS thiếu evidence, RETURN thiếu feedback | PASS | 400/422 và DB không đổi, dùng evidence UUID của version thật khác |
| Wrong state | PASS cho toàn state matrix | DRAFT sau RETURN không nhận decision mới; các state còn lại kiểm ở component |
| Method/media negotiation | PASS | Direct S04: 405/415/406 và DB không đổi |
| Concurrency cùng/khác key | PASS | RETURN cùng key: 200/200; khác key: 200/412; mỗi version chỉ thêm một decision/audit. PASS race kiểm ở component |
| Source changed/unknown/unavailable; receipt sai scope/SHA/type/TTL; body timeout/oversize | PASS | Stale GitHub và unreachable source-hop đã PASS trên slice trước; receipt malformed/expired/wrong-scope chỉ kiểm bằng controlled tests |
| Audit/snapshot failure rollback, RLS/append-only, binding/revision đổi lúc HTTP | PASS | Có DB readback/replay; không ép lỗi DB, thay binding hoặc tạo race revoke xuyên service trên runtime dùng chung |
| Durability | Application restart test PASS | Container S04 restart/replay PASS trên slice trước |

Không công bố toàn bộ happy/bad case đã E2E live. Scope security/receipt/rollback có
component proof; các mục live NOT RUN và Gateway envelope GAP được giữ rõ khi review.
Case revoke trước fresh khác với race thu hồi sau ALLOW, không suy guarantee atomic.

## Giới hạn còn lại

| Phần | Trạng thái và tác động |
| --- | --- |
| Repository-free — ngoài contract hiện tại | API-100 yêu cầu repositoryConnectionId; API-105 yêu cầu repository context kể cả sourceRelationship=INDEPENDENT; S01 API-039 yêu cầu repo cho DOCUMENT_*. Không chặn luồng có repo. Chỉ cần Owner/S01/S04 duyệt contract mới nếu sản phẩm muốn tạo/review document không gắn repo |
| Revocation xuyên service — risk TOCTOU | S01 có thể ALLOW, sau đó quyền bị thu hồi trước commit S04. API-120 vẫn fresh check từng mutation/replay, không cache ALLOW. Master Decision yêu cầu atomic state/audit trong DB cùng service và fresh check; chưa thấy yêu cầu transaction atomic xuyên S01/S04. Không coi bảo đảm mạnh hơn này là blocker review hiện tại |
| Gateway — JWT lỗi | Evidence trước đó: Gateway 401 thiếu Problem body; direct S04 trả đúng. Cần sửa handler Gateway để đạt LD-D11 toàn đường đi |
| Timeout Gateway/S01 — risk vận hành | Gateway mặc định 5 giây có thể trả 504 trước khi S04 commit xong; client phải đọc lại hoặc replay đúng key/body, không suy 504 là rollback. Local hiện đặt 30 giây để bao phủ chuỗi; chưa đo SLA production. Lookup binding S01 mặc định 1,5 giây đã tái hiện HttpTimeoutException trên local giới hạn CPU; fail closed khi mất effective scope. Không phải DB thiếu grant; chưa sửa timeout S01 trong API-120 |
| Nghiệm thu rộng hơn | Onboarding connection/grant đầu vào và Golden Flow đầy đủ không được suy thành PASS từ Staff slice. Remote CI/reviewer/QA được kiểm riêng |

Không mở policy repository-free, sửa Gateway/S01 hoặc mở rộng nghiệp vụ khác trong thay đổi API-120 này. Master Decision giữ nguyên.

### Dependency và contract đã đối chiếu

Repo GitHub test hiện hữu được dùng lại qua repository connection S02; private key của GitHub App chỉ được mount vào S02. API-105 không nhận key hay yêu cầu một GitHub repo riêng. Target/SHA/config được S02 xác minh; S04 lưu binding đó để API-120 validate lại.

- S04 develop `0624260` và nhánh API-105 v2 `a382ed6` có OpenAPI S04 giống nhau theo SHA256; request cần content/targetKind/targetRef/sourceRelationship. Nhánh developer-document-apis đời trước `e801e68` là snapshot cũ, không thay contract v2 đã merge.
- S01 source-resolve `cc928b2` và fresh-auth `412bdee` đều quy định DOCUMENT_* cần repositoryConnectionId và active VERIFIED grant. Nhánh S02 source-resolve `562d4fe` có API-069, Service JWT source:resolve và snapshot SHA/config.
- Với document có repo, HTTPS source-resolve, workload scope, migration V8/V9, connection/grant và runtime là dependency tích hợp, không phải thiếu contract. Rủi ro còn lại nằm ở timeout/availability và acceptance evidence.
- INDEPENDENT nghĩa nội dung chỉ ghi nhận repository context; không đồng nghĩa repo null và không tự miễn source guard. Repository-free chỉ cần thiết kế thêm nếu được đưa vào yêu cầu sản phẩm.

Thu hồi quyền phải được kiểm bằng hai nhóm riêng: revoke **trước** request thì fresh check phải từ chối và không mutate; revoke **sau ALLOW nhưng trước commit** là race xuyên service chưa có guarantee atomic. Không được dùng kết quả nhóm đầu để khẳng định đã chứng minh nhóm sau.

## Vận hành và chạy lại

Gateway local http://127.0.0.1:8080; S01/S02/S04 dùng HTTPS ở 8081/8082/8084. Mỗi application container giới hạn 0,5 CPU / 512 MiB; JVM heap 256 MiB, pool 3. S04 không giữ GitHub App key hoặc S01 private signing key.

Adapter cần S04_SOURCE_VALIDATION_ENABLED=true, HTTPS S01_SOURCE_SERVICE_TOKEN_URI và S02_SOURCE_VALIDATION_URI, file S04_SOURCE_WORKLOAD_SECRET_PATH ngoài Git, truststore và workload allowlist đúng scope. Mặc định tắt adapter vẫn fail closed; source timeout mặc định 17 giây, token 3 giây, response tối đa 256 KiB. Không tắt SSL verification hoặc tự backfill binding.

Chuỗi authoring cần thêm S02_SOURCE_RESOLVE_URI tới HTTPS API-069, S04_SOURCE_RESOLVE_ALLOW_INSECURE_HTTP=false và workload source:resolve. Local đã backup DB và để Flyway nâng từ V7 lên V9; giữ 0,5 CPU/512 MiB cho mỗi app. GATEWAY_RESPONSE_TIMEOUT=30s là cấu hình local private, không đổi default production trong repository.

S01_READ_ACCESS_CONTEXT_URI và S01_REVIEW_QUEUE_ACCESS_CONTEXT_URI local cũng
phải trỏ HTTPS khi S01 bật TLS. Compose mới có default HTTP cho read client; chỉ giữ
S01_REVIEW_ACCESS_CONTEXT_URI=https không đủ nếu biến read đã được compose đặt sẵn.

Từ repository root, dùng [collection API-120](../../tests/postman/liv118-review.postman_collection.json):

```powershell
python scripts/run_api120_live_newman.py --folder "07 Live Submit to Staff PASS" --environment C:/PRIVATE/LIV-118.environment.json --ca-file C:/PRIVATE/ca.crt --output C:/PRIVATE/newman-summary.json
python scripts/test_api120_live_flow.py --phase flow --environment C:/PRIVATE/LIV-118.environment.json --ca-file C:/PRIVATE/ca.crt --output C:/PRIVATE/flow-summary.json
python scripts/test_api120_live_flow.py --phase guards --environment C:/PRIVATE/LIV-118-guards.environment.json --ca-file C:/PRIVATE/ca.crt --output C:/PRIVATE/guards-summary.json
python scripts/run_api120_authoring_newman.py --environment C:/PRIVATE/LIV-118-authoring.environment.json --ca-file C:/PRIVATE/ca.crt --output C:/PRIVATE/authoring-summary.json
```

Folder 07 cần s01Url, s04Url, email/password Staff, developerEmail/developerPassword, flowVersionId, flowEvidenceId, flowSubmitKey, flowPassKey; dùng Draft và key chưa tiêu thụ. Runner Python cần thêm liveS04Url, liveRepositoryId, liveGuardCases (map các case flow/source-unavailable/stale với versionId/evidenceId/sourceSha), Docker PostgreSQL để đọc DB và CA hợp lệ. --resume-submit chỉ phục hồi đúng Submit đã mất response ở revision 1, không tính là fresh Submit mới. Phase restart cần --baseline trỏ flow summary và chủ động restart S04 local. Phase source_failure cần cô lập lỗi đường S04→source; khôi phục endpoint trước phase recovery. Runner không tự cấu hình fault hoặc seed DB.

Bundle private mới: C:/Users/TP/LivingDocs-local-setup/liv118-live-20261204; TLS/runtime ở bundle liv118-live-20261203. Không commit environment, credentials, DB backup, private key, JAR hoặc raw Newman. Harness SQL fixtures lịch sử không dùng làm bằng chứng tích hợp thật hiện tại.

Chuỗi authoring dùng bundle `liv118-authoring-live-20261204`, runner ghép collection
authoring A-C có sẵn với folder `08 Live authoring to Staff PASS` riêng API-120.
Environment cần s01Base/s02Base (HTTPS), s04Base/s01Url (Gateway), tenantId,
workspaceId, repositoryConnectionId, collectionId, targetKind/targetRef,
s04WorkloadSecret, developerEmail/developerPassword và email/password Staff.
Runner lấy JWT thật khi chạy, xóa raw report/environment tạm và chỉ giữ summary
đã lọc secret. Chạy đầy đủ mỗi lượt sẽ tạo Document/Draft mới trong môi trường test.

Phase guards cần ba case guards/same-key/different-key đang STAFF_REVIEW/revision 1,
do API tạo, chưa có review decision và đã có hai version audits. Mỗi lượt tiêu thụ các
version này; runner không reset hoặc tự tạo dữ liệu. Bundle private: liv118-review-guards-20261204.

API-109, Manager và Publish là capability đọc hoặc bước sau Staff Decision, không phải
dependency chặn review riêng API-120. Code review cần đọc cùng ma trận coverage/risk;
merge/Done vẫn cần commit được kiểm CI, reviewer độc lập và QA/Owner acceptance đúng scope.

## Nguồn và mức độ xác thực

| Nguồn | Xuất xứ/thời gian và giá trị |
| --- | --- |
| [Jira LIV-118](https://huutiense25.atlassian.net/browse/LIV-118) | Reporter Owner TIỀN HUỲNH PHẠM HỮU; updated 08/11/2026; đọc trực tiếp 04/12. Scope state/decision/audit, restart và invalid mutation; In Progress không chứng minh test PASS |
| [Master Decision trong repo](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md) | Snapshot 13/11, Git author huutienSE tại e32b1c3 ngày 14/11; đối chiếu 04/12. LD-D10 trusted/fresh/fail closed, LD-D11/12 HTTP envelope, LD-D17 test có state/security/idempotency/RLS; giữ nguyên file |
| [Owner published Master v1](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/18841604) | Owner TIỀN HUỲNH PHẠM HỮU, 13/11/2026; đã xác minh tác giả khi đọc 03/12. Nguồn quyết định, không phải evidence runtime |
| [S01](../../contracts/openapi/s01-identity.yaml), [S02](../../contracts/openapi/s02-repository.yaml), [S04](../../contracts/openapi/s04-document-review.yaml) | Contract version-control tại develop 0624260, đối chiếu consumer/receiver. Contract candidate không tự thành Owner approval hoặc live PASS |
| Contract authoring/fresh/source tại các nhánh đã đối chiếu | S04 a382ed6 và S01 cc928b2, S02 562d4fe: Git author nhanhehehe, 03–04/12; S01 fresh 412bdee: huutienSE, 24/11. Fetch và so sánh source 04/12; S04 v2 đã vào develop 0624260 qua PR #48. Chứng minh field/semantics đang triển khai, không tự mở quyền repository-free |
| [Manifest kiểm thử](LIV-118-test-evidence.json) | Kết quả lệnh, HTTP, DB local theo ngày/baseline; phân biệt component/live/lịch sử. Không thay CI/QA hoặc SLA production |
