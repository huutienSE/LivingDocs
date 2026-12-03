# LIV-118 — API-120 Staff Decision

**Tác giả:** Codex. **Cập nhật:** 03/12/2026, UTC+7.
**Nhánh:** `feature/LIV-118-s04-review-state-persistence`.
**Trạng thái:** component regression và local API-120 integration slice **PASS** qua
Gateway/S01/S02/GitHub/PostgreSQL thật. Chưa là nghiệm thu toàn Golden Flow hoặc task Done.

## Phạm vi và trạng thái code

`POST /api/v1/document-versions/{versionId}/staff-decisions` xử lý Staff PASS và
RETURN_FOR_REVISION, lưu trạng thái và audit trong DB canonical S04.

Nhánh đã nhận `develop` tại `b39a6f2` bằng merge `c75976f`, gồm source resolve/validate,
receiver repository binding S02 và Service JWT source:resolve cho S04.
Đồng bộ code không xác nhận tích hợp live đã hoàn tất.

| Hạng mục | Triển khai |
| --- | --- |
| Authentication/authority | Verify User JWT; API-038 lấy Identity, tenant và effective workspace/repository grants; yêu cầu STAFF + DOCUMENT_STAFF_REVIEW |
| Fresh authorization | Xin Service JWT từ S01 và gọi API-039 cho mỗi PASS/RETURN/exact replay; kiểm action, scope, decision và thời gian |
| PASS | Chuyển STAFF_REVIEW → MANAGER_APPROVAL khi đủ state/evidence/source validation |
| RETURN_FOR_REVISION | Chuyển cùng version về DRAFT; bắt buộc feedback |
| Concurrency/retry | Strong If-Match; thiếu 428, stale 412; idempotency conflict 409; exact replay trả snapshot đã lưu |
| Persistence | JPA/Flyway/RLS; khóa version và scope; version/decision/response snapshot/audit cùng transaction |
| Audit | Ghi actor, quyết định, trạng thái, correlation và fresh decision evidence; không lưu token/secret |

Read transaction dưới RLS xác định resource/scope rồi đóng trước HTTP S01. Sau
ALLOW, write transaction khóa và kiểm lại scope/revision/state/evidence/idempotency.
Exact replay vẫn phải qua authority hiện hành trước khi trả snapshot.
Source guard áp dụng cho PASS mới; RETURN và exact replay không gọi source validation mới.

## Tích hợp source validation API-070

`S02SourceReviewValidator` là HTTP adapter production của `SourceReviewValidator`.
Adapter dùng workload credential riêng của S04 để xin Service JWT từ S01: audience
`livingdocs-s02-internal`, operation `source:validate`, POST
`/internal/v1/source/validate`, đúng tenant/workspace/repository. Không gửi User JWT
hoặc assertion của API-039 sang S02.

Request API-070 lấy `repositoryConnectionId`, `targetKind`, `targetRef`, `boundHeadSha`
và `configRevision` từ dữ liệu canonical S04. Repository đưa provenance đã có trong
migration V4 vào model Review; không bổ sung migration hoặc tự suy binding cho dữ liệu cũ.

```text
User JWT → S01 API-038 → scope S04 → fresh API-039
  → transaction ngắn: replay hoặc kiểm state/revision/evidence, lấy binding
  → đóng transaction → S01 cấp Service JWT source:validate → S02 API-070
  → transaction ghi: khóa lại version/scope, kiểm lại toàn bộ snapshot và hạn receipt
  → version + decision + response snapshot + audit cùng commit
```

Receipt phải là `SOURCE_VALIDATED`, `PASS/CURRENT`, có validation UUID, đúng scope,
target/ref/config/SHA, source revision hợp lệ, checkedAt mới và chưa hết hạn; TTL không
vượt 30 giây theo contract S02 hiện tại. Audit giữ receipt ID, target/ref/config,
sourceRevision, SHA và thời gian. Binding/state/revision đổi trong lúc HTTP trả 412;
receipt sai/hết hạn hoặc lỗi dependency không ghi decision/audit/state.

| Phản hồi S02 | Phản hồi S04 |
| --- | --- |
| 409 STALE_SHA / CONFIG_CHANGED / CONNECTION_INACTIVE; 404 UNKNOWN_REF / UNKNOWN_CONNECTION | 409 SOURCE_CHANGED_REVALIDATION_REQUIRED |
| Receipt sai/malformed/hết hạn; 401/403 service identity; timeout/redirect/oversize; lỗi 5xx hoặc lỗi khác | 503 SOURCE_VALIDATION_UNAVAILABLE |

Không retry hoặc cache receipt. Hai endpoint phải dùng HTTPS, trust CA qua JVM
truststore; không tắt certificate verification. Giới hạn response 256 KiB, token
issuance 3 giây và API-070 mặc định 17 giây (S02 mặc định 15 giây). Đây là giới hạn
transport, chưa là SLA đã đo của flow.

Cấu hình runtime:

| Biến | Giá trị / yêu cầu |
| --- | --- |
| S04_SOURCE_VALIDATION_ENABLED | `true` để đăng ký adapter; mặc định `false`, PASS repository-bound vẫn fail closed |
| S01_SOURCE_SERVICE_TOKEN_URI | HTTPS tới `/internal/v1/auth/service-tokens` của S01 |
| S02_SOURCE_VALIDATION_URI | HTTPS tới `/internal/v1/source/validate` của S02 |
| S04_SOURCE_WORKLOAD_SECRET_PATH | File secret riêng workload s04, ngoài Git |
| S04_SOURCE_TIMEOUT_SECONDS | Mặc định 17, cho phép 1–30; phải phù hợp budget S02 |

S01 workload registry phải cho phép đúng operation và scope. S02 cần JWKS S01,
HTTPS, DB V1–V3, connection/tracked target và GitHub App hợp lệ. S04 không giữ GitHub
App key hay private signing key của S01.

## Giới hạn tích hợp và tác động runtime

### Kết quả live ngày 03/12/2026

GitHub App demo `LivingDocs S02 Hai Demo 20261203` (App ID `6036734`) được cài
chỉ vào [nguyenxuanhai-arch/livingdocs-s02-demo](https://github.com/nguyenxuanhai-arch/livingdocs-s02-demo),
installation `188510746`, repository ID `1481691923`. App chỉ có Contents,
Pull requests và Metadata read-only. S02 tự xin installation token thu hẹp đúng
một repository; GitHub App key được mount read-only riêng cho S02, ngoài Git.

Điều kiện ban đầu được chuẩn bị bằng admin bootstrap DB có backup, sử dụng App,
installation/repository IDs và README đã đọc từ GitHub thật; source binding lấy từ
API-069 thật. Đây không phải nghiệm thu API-047 tạo connection hoặc document producer.
Một identity demo riêng được Register/Invite/Accept qua S01 rồi được B gán Tenant Owner
bằng operator CLI có audit, để tách người yêu cầu grant khỏi người xác minh.
Identity này chỉ phục vụ demo trong tenant B; không đổi role của các tài khoản A/B/C.
Grant cho B được requester đó tạo qua API S01, B xác minh qua S01 → S02 thật;
không dùng SQL để đặt VERIFIED. 7 grants PENDING ở các tenant mẫu khác được giữ nguyên.

| Kiểm tra live | Kết quả và bằng chứng |
| --- | --- |
| GitHub identity/installation | GET App, installation và narrowed repository token xác nhận đúng App, selected repository và quyền read-only |
| Grant B | API request 201; verify 200, VERIFIED/effective=true; requester tự verify bị 403 SELF_VERIFICATION_DENIED |
| Source resolve | S04 workload Service JWT → S02 API-069 → GitHub trả SHA/config thực |
| Staff PASS | Qua Gateway → API-038/039 → API-070 → DB: 200, IN_REVIEW/MANAGER_APPROVAL, revision 1, một decision và một audit |
| Audit receipt | Có validationId thực của S02, đúng SHA/config và sourceRevision; receipt không lấy từ request client |
| Exact replay | 200, body/ETag gốc; không tăng số decision/audit |
| Idempotency conflict | Đổi body với key cũ: 409 IDEMPOTENCY_CONFLICT |
| RETURN | 200, cùng version về DRAFT, revision tăng một; một decision/audit |
| Source stale thật | Sau commit GitHub mới, PASS của version còn gắn SHA cũ trả 409 SOURCE_CHANGED_REVALIDATION_REQUIRED; revision 0, không decision/audit |
| Restart S04 | State/audit bền vững; exact replay vẫn 200 sau restart và sau khi GitHub head đã đổi |
| S02 outage | Dừng S02 thật: API-120 trả 403 REVIEW_FORBIDDEN từ effective scope; DB không đổi. Đây là binding/authorization failure trước source validation |
| S02 recovery | Start S02, kiểm readiness và API-069 thật; RETURN dùng key chưa tiêu thụ thành công, atomic DRAFT/decision/audit |
| Newman | Folder 06 Live source validation: 4 requests / 4 assertions, 0 failure, không skip; fresh PASS trên một version riêng, exact replay và stale-source qua Gateway |

Chuyển head thật:
`785f11528ca95cb2897ce7dc7c68ad461c6398d8` →
`50b81213ed069570f6011e4a2b78bc26111a4845`.
Các version đã review không bị sửa source binding để vượt stale guard.

Evidence đã lọc secret nằm trong manifest `s02SourceIntegration.realBusinessFlow`;
raw Newman/environment/SQL và run logs giữ ngoài Git tại bundle local.
Lần verify grant đầu trả 503 BINDING_UNAVAILABLE; một lần retry riêng sau đó trả
200 và mới ghi VERIFIED. Nguyên nhân transient chưa được xác định/đo SLA; không
ẩn lần lỗi này hoặc bật retry/fallback trong production client.

Để test thủ công, import environment `LIV-118-Live-TLS.postman_environment.json`
trong bundle và chọn folder 06. Đã để sẵn một version mới `STAFF_REVIEW`, bound
vào head mới; password/JWT trong environment export để trống.

| Phần chờ tích hợp | Hiện trạng | Tác động / điều kiện hoàn tất |
| --- | --- | --- |
| S01 → S02 repository binding | Receiver và runtime đã kiểm qua verify grant B/API-038/039 thật, đúng tenant/workspace/repository/bindingRevision | Chưa có atomic revocation guarantee xuyên service; transient lần verify đầu và SLA cần đánh giá thêm |
| S04 → S02 source validation | Positive PASS, stale-source, audit receipt và source resolve đã chạy với GitHub thật | Chưa nghiệm thu toàn Publish/Manager/FE hoặc môi trường production |
| Persisted source binding | Demo dùng binding/SHA/config thật từ S02, được admin bootstrap có kiểm soát | Chưa kiểm producer/API-047 tạo dữ liệu đầu vào; legacy binding thiếu vẫn fail closed, không tự backfill |
| Repository-free | Fresh DOCUMENT_* chưa hỗ trợ document không gắn repository | Nếu đủ quyền ban đầu thì 503 AUTHORIZATION_UNAVAILABLE; nếu API-038 đã loại Document permission thì 403. Cần chốt contract S01–S04 trước khi mở positive path |
| Revocation | S01 evaluation và S04 commit là hai thời điểm | Không có atomic revocation guarantee xuyên service; cần kiểm chứng các race theo contract |
| Môi trường live | Gateway local HTTP ingress, S01/S02/S04 HTTPS với CA tin cậy; GitHub App/key/connection thật đã cấu hình; B có grant VERIFIED và bộ version demo riêng | Local Staff slice đã PASS. App demo read-only này không đáp ứng profile onboarding API-046 đầy đủ (write/checks/events); API-047 và document producer chưa nằm trong kiểm thử |

Binding xác nhận connection thuộc scope và còn hiệu lực; API-070 xác nhận source
SHA hiện hành. Fresh ALLOW không thay thế source validation.

## Điều kiện vận hành và nghiệm thu

### Local runtime 03/12/2026

Bundle runtime nằm ngoài Git tại
`C:\Users\TP\LivingDocs-local-setup\liv118-live-20261203`:
`live.compose.json` (private runtime configuration), `tls/ca.crt` (CA công khai),
`verification.json` (evidence đã lọc secret), `LIV-118-Live-TLS.postman_environment.json`
(credential/token trống). Secret và private key không đưa vào report hoặc Git.

Đã backup DB dạng custom và kiểm TOC trước migration. S02 tự áp V4–V5 bằng Flyway;
không sửa hoặc hạ migration S04 V7 của DB hiện có. Grants được xác minh bằng API
S01/S02, không đặt VERIFIED bằng SQL. Connection/version demo được admin bootstrap
từ dữ liệu GitHub/S02 thực, như giới hạn đã nêu ở phần live.

Gateway: `http://127.0.0.1:8080`; S01/S02/S04:
`https://127.0.0.1:8081`, `:8082`, `:8084`. JVM giữ public CA mặc định và bổ sung CA
local; các hop nội bộ kiểm certificate/hostname. Khi gọi trực tiếp bằng Postman,
import CA local vào phần CA Certificates, giữ SSL certificate verification bật.
Không dùng HTTP cũ để gọi trực tiếp các port service đã chuyển sang HTTPS.

Mỗi application container giới hạn 0.5 CPU / 512 MiB, không swap thêm; JVM heap
256 MiB, Hikari pool 3, log 2 file × 5 MiB. Chỉ mount server keystore/truststore cho
service cần TLS; registry workload chỉ vào S01 và caller secret chỉ vào S04.
CA private key, DB backup và S01 signing key không được mount vào S04/S02.

Khởi động lại đúng cấu hình local từ repository root:

```powershell
docker compose --env-file infrastructure/docker/.env `
  -f infrastructure/docker/compose.yaml `
  -f C:/Users/TP/LivingDocs-local-setup/liv118-live-20261203/live.compose.json `
  up -d --no-build redis identity-organization-service repository-integration-service document-governance-service api-gateway
```

Positive slice đã cấu hình GitHub App private key/client ID riêng cho S02,
installation trên repository thật, connection/tracked target hợp lệ và grant được
xác minh qua S02. Dữ liệu version/evidence được admin bootstrap bằng binding thực;
producer tự tạo các dữ liệu này vẫn cần nghiệm thu riêng.
Không dùng S01 JWT private key thay GitHub App key. Repo-free fresh contract vẫn
chưa được mở trong đợt tích hợp này.

- S01/Gateway/S04 verify cùng issuer/audience/JWKS theo contract; workload s04 và
  allowlist phù hợp, credential nằm ngoài Git, transport tin cậy.
- S01 cấu hình binding URL tới S02 thật. S02 xác minh Service JWT và đọc connection
  canonical; GitHub credential do S02 sở hữu.
- DB cũ cần backup, bootstrap HTTP writer role trước V7 theo runbook S01, rồi để
  Flyway áp các version còn thiếu tới V9. Không sửa migration đã áp dụng.
- Có actor/effective grant/connection hợp lệ và version đúng STAFF_REVIEW với
  ETag, evidence và source binding canonical.
- Kiểm request thực, DB readback và restart cho PASS/RETURN/replay; sai quyền,
  revoked/stale source, conflict và upstream outage không tạo partial mutation.

[Collection API-120](../../tests/postman/liv118-review.postman_collection.json)
giữ các phase Staff review, workload unavailable, revoked Staff, revoked tenant và
S01 unavailable. Runner hiện hữu `scripts/test_api120_s01_integration.py` là harness
lịch sử với SQL fixtures và giả định grant trước S01 V9; chưa dùng để nghiệm thu
live integration hiện tại. Folder `06 Live source validation` dùng resource/credential
thật do môi trường cung cấp, không tạo dữ liệu hay grants. Chạy riêng folder này;
không chạy cả collection bằng harness lịch sử để kết luận E2E hiện tại.

## Kiểm chứng

| Kiểm tra | Bằng chứng | Phạm vi kết luận |
| --- | --- | --- |
| Final pre-push regression | 101 tests PASS, 0 failure/error/skip; BUILD SUCCESS, 03/12/2026 13:05:23 UTC+7; target/liv118-final-prepush-verify.log | Bao gồm assertion migration count V4 của DB test mới; không áp số V4 lên DB local đã có V7 |
| Reusable live runner | scripts/run_api120_live_newman.py chạy thành công: 4 requests / 4 assertions, 0 failure | Lượt pre-push dùng key đã có nên kiểm replay và stale; fresh PASS đã được ghi bằng chứng ở lượt live ban đầu. Runner không provisioning, không direct SQL, không xuất raw credentials |
| Local real-service transport/workload | S01/S02/S04 HTTPS health 200; JWKS 200; account B login/API-038 200; Service JWT issuance 200; S02 connection sai scope trả 404 UNKNOWN_CONNECTION | Dùng service và credential thật; negative scope probe không tạo resource và không chứng minh source SHA hiện hành |
| Gateway → HTTPS downstream | Login 200, API-038 200; S04 missing-version probe trả 404 DOCUMENT_VERSION_NOT_FOUND | Kiểm routing/JWT/CA giữa các service thật; probe không tạo version và không phải business PASS |
| DB/runtime | Backup TOC hợp lệ; S01 V9, S02 V5, S04 V7; 7 grants PENDING ở tenant mẫu giữ nguyên; B có grant VERIFIED và 6 version demo riêng | Không reset volume; không đặt VERIFIED bằng SQL. Restart S04/S02 có chủ đích để kiểm durability/outage, không có OOM ở kiểm tra cuối |
| S04 Maven verify sau tích hợp API-070 | 101 tests PASS, 0 failure/error/skip; BUILD SUCCESS, 03/12/2026 00:18:36 UTC+7; target/liv118-s02-adapter-verify.log | PostgreSQL/RLS/restart/rollback/replay và controlled HTTP adapter tests; không phải live S01/S02/GitHub |
| S02 JWT/HTTP sau đồng bộ develop b39a6f2 | 30 tests PASS, 0 failure/error/skip; BUILD SUCCESS, 03/12/2026 12:05:00 UTC+7; target/liv118-binding-contract-check.log của S02 | S01WorkloadTrustTests và SourceServiceJwtHttpTests; không chạy DB binding integration hoặc E2E GitHub trong lượt kiểm tra này |
| S04 regression sau đồng bộ develop b39a6f2 | 101 tests PASS, 0 failure/error/skip; BUILD SUCCESS, 03/12/2026 12:05:41 UTC+7; target/liv118-develop-b39a6f2-verify.log | Xác nhận phần adapter/local S04 còn hoạt động sau merge; không thay thế live chain |
| HTTP adapter regression | 8 tests PASS trong suite trên: exact token scope/body, receipt sai scope/binding/SHA/thời gian/type, lỗi upstream, body timeout/oversize, HTTPS/path enforcement, thiếu provenance/secret | Test server cục bộ chỉ dùng trong test; production adapter không có cấu hình bỏ HTTPS |
| Source transaction/concurrency | DB tests xác nhận source validation ngoài transaction; binding đổi trong lúc gọi trả 412, không ghi decision/audit; provenance vào response và audit | Component proof với PostgreSQL thật, source authority được kiểm soát |
| Postman/Compose/static | Collection JSON hợp lệ; folder live có 4 request, không skip/pre-request; docker compose config hợp lệ; git diff --check sạch | Static checks bổ sung cho Newman live 4 requests / 4 assertions đã chạy |
| S04 Maven verify | 91 tests PASS, 0 failure/error/skip; BUILD SUCCESS, 30/11/2026 21:54:16 UTC+7; target/liv118-s01-v9-verify.log | Component/regression với PostgreSQL và test doubles theo suite; không phải live S02 integration |
| OpenAPI/Gateway | 6 specs hợp lệ; 122 catalog APIs / 99 exact public method-path / 23 route groups | Static contract/routing; không chứng minh authorization/source runtime |
| Live S01/S02/S04/GitHub API-120 | PASS local Staff slice, xem bảng live ở trên | Có admin bootstrap preconditions; không phải API-047/producer/Manager/Publish/FE hoặc Golden Flow |
| Newman lịch sử | 38 requests / 75 assertions, 32 runner checks PASS; 26/11/2026 21:34:45 UTC+7 | S01/S04 và controlled authority setup trước S01 V9; không dùng làm evidence tích hợp live hiện tại |
| Remote CI / reviewer / QA / deployment | Chưa xác minh | Cần gate riêng trước merge/nghiệm thu |

Lệnh component regression từ `backend/document-governance-service`:

```powershell
mvn -B -ntp verify
```

Runner live có thể dùng lại từ repository root, cần Node.js/npm và environment
private đã điền credential/resource thật; runner không seed DB, không bỏ SSL validation,
raw Newman tạm được xóa sau chạy, chỉ xuất summary đã lọc secret:

```powershell
python scripts/run_api120_live_newman.py `
  --environment C:/PRIVATE/LIV-118.environment.json `
  --ca-file C:/PRIVATE/ca.crt `
  --output C:/PRIVATE/LIV-118-newman-summary.json
```

PASS mới cần version STAFF_REVIEW chưa dùng key; chạy lại key/body cũ chỉ kiểm replay.
DB readback/restart/outage là evidence riêng, runner Newman không tự công bố các kiểm tra đó.

[Manifest](LIV-118-test-evidence.json) ghi hiện trạng ở `s02SourceIntegration`;
các section trước là evidence lịch sử. JAR/log trong target không được commit.

## Đối chiếu Master Decision

| Yêu cầu | Hiện trạng |
| --- | --- |
| LD-D02/03/06 — layered/JPA/DTO/mapper | Service interface/implementation, DTO class, MapStruct và JPA persistence đã có |
| LD-D04/05 — migration/tenant isolation | Flyway validate, transaction-local RLS, locking/rollback tests |
| LD-D10 — trusted authority/fresh | API-038/039/070 đã kiểm live cho Staff slice; source HTTP ngoài transaction, recheck trước write; đầy đủ lifecycle và production chưa nghiệm thu |
| LD-D11/12 — HTTP contract | Typed success envelope, strong ETag, RFC 9457 và stable error codes |
| LD-D17 — real evidence | Component/static checks, live source/grant/DB assertions và Newman 4/4 đã chạy; QA/Owner nghiệm thu riêng |

Scope thay đổi mới chỉ gồm adapter source validation cho API-120, projection/mapping
binding, transaction recheck, tests, configuration, collection/runner và báo cáo.
Không bổ sung endpoint/schema migration mới, sửa policy S01/S02, triển khai API-047,
document producer, Manager/Publish hoặc platform observability trong thay đổi này.
Master Decision giữ nguyên; những hạng mục toàn hệ thống không được suy thành đã
đáp ứng chỉ từ Staff slice PASS.

## Nguồn và độ tin cậy

| Nguồn | Tác giả / thời gian / nơi đăng | Giá trị và giới hạn |
| --- | --- | --- |
| [LIV-118](https://huutiense25.atlassian.net/browse/LIV-118) | Jira LivingDocsPro; reporter TIỀN HUỲNH PHẠM HỮU; updated 08/11/2026 15:55:36 UTC+7; đọc 30/11 | Scope state/decision/audit và restart/invalid mutation; status In Progress không là evidence PASS |
| [S01 OpenAPI](../../contracts/openapi/s01-identity.yaml), [API-120 OpenAPI](../../contracts/openapi/s04-document-review.yaml) | Repository tại merge bdd09c0; đối chiếu source 30/11 | Wire contract và implementation hiện hành; YAML không chứng minh live integration |
| [PR #37](https://github.com/huutienSE/LivingDocs/pull/37), [PR #38](https://github.com/huutienSE/LivingDocs/pull/38) | GitHub; develop merge 2efd43e do Huynh Pham Huu Tien qua GitHub, 30/11/2026 03:39:29 UTC+7 | S01 grant/onboarding baseline đã merge; chưa chứng minh S04 runtime |
| [S02 integration contract](https://github.com/huutienSE/LivingDocs/blob/cfc0b9e688a01715db3110fe303572db1c10c20d/docs/implementation/S02/Flow1-S01-S02-tich-hop-va-E2E.md) | Repository nhóm S02; commit cfc0b9e, Phan Văn Tiến, 28/11/2026 02:38:58 UTC+7; đọc 30/11 | Bằng chứng implementation receiver/contract ngoài develop; không là bằng chứng service đang chạy tại môi trường S04 |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md), [Standards v3](../engineering/LivingDocs_Backend_Engineering_Standards_v3.md) | Tài liệu nội bộ repository; Master snapshot 13/11, Git author huutienSE tại e32b1c3 ngày 14/11; đối chiếu 30/11 | Quy tắc kiến trúc, guards và evidence; giữ nguyên file, không thay approved contract |
| [Grant runbook](authorization/LIV-162-pr3-grant-lifecycle.md), [onboarding runbook](authorization/LIV-163-pr4-onboarding-admin.md) | Tài liệu S01 nhận từ develop, đọc 30/11 | Migration/configuration và dependency; kết quả của service khác không thay kiểm chứng API-120 |
| [Jira LIV-118](https://huutiense25.atlassian.net/browse/LIV-118) và [source validation dependency](https://huutiense25.atlassian.net/browse/LIV-122) | Reporter Owner TIỀN HUỲNH PHẠM HỮU; đọc trực tiếp 03/12/2026; cả hai In Progress | Scope guarded mutation, canonical persistence, current/stale/unknown/unavailable; Jira không chứng minh runtime PASS |
| [Owner Master Decision v1](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/18841604) | Published version author Owner TIỀN HUỲNH PHẠM HỮU, 13/11/2026 01:18:11 UTC+7; đọc 03/12 | Đã xác minh account tác giả; nguồn quy tắc, không phải báo cáo chạy test hiện tại |
| [S02 OpenAPI](../../contracts/openapi/s02-repository.yaml) và [bàn giao S02](S02/LIV-122-Ban-giao-va-kiem-thu.md) | Nhận qua develop 97c2f76; báo cáo cập nhật bởi Phan Văn Tiến tại 1c92c7d, 02/12/2026 00:29:29 UTC+7; đọc 03/12 | Đối chiếu Controller/DTO/identity mapper thực tế; contract vẫn INTERNAL_CANDIDATE. Evidence live của S02 không thay kiểm chứng S04 E2E |
| [Repository binding handoff](S02/Flow1-S01-S02-tich-hop-va-E2E.md), S02 RepositoryBindingController/Service/View và JWT mapper | Nhận qua develop b39a6f2, PR #42/#43/#44; đối chiếu source trực tiếp 03/12/2026 | Receiver và wire fields đã hiện diện; runtime S04 E2E chưa được nghiệm thu. API-069 cho phép S04 resolve nhưng API-120 vẫn validate binding canonical đã lưu, không tự backfill legacy ref/config |
