# LIV-143 — API-113 Submit Draft

**Tác giả:** Codex. **Cập nhật:** 30/11/2026, UTC+7.
**Nhánh:** `feature/LIV-143-s04-submit-draft-for-staff-review`.
**Trạng thái:** implementation đã có; tích hợp live Gateway/S01/S02/S04 sau đồng bộ **BLOCKED**.

## Phạm vi và trạng thái code

`POST /api/v1/document-versions/{versionId}/submit` chuyển Draft hoặc Draft được
trả về sang `IN_REVIEW / STAFF_REVIEW`, giữ lịch sử và lưu receipt/audit nguyên tử.

Nhánh nhận `develop` tại `2efd43eeaa35282a57d779f7f5557a8b6129f0fb` bằng merge
`f5349fe`, gồm repository grant lifecycle và tenant/workspace administration của S01.
Đồng bộ source không xác nhận live integration hoặc task Done.

| Hạng mục | Triển khai |
| --- | --- |
| JWT và authority | S04 verify issuer/audience/JWKS/expiry; API-038 cung cấp Identity, tenant và effective grants |
| Local permission | DEVELOPER + DOCUMENT_AUTHOR + WORKSPACE_VIEW trong cùng workspace grant; đúng tenant và repository scope |
| Fresh authorization | S01 cấp Service JWT; API-039 đánh giá DOCUMENT_AUTHOR với User JWT + service assertion; kiểm action/scope/thời gian |
| Submit/resubmit | Chỉ DRAFT có reviewStage null; success vào STAFF_REVIEW trên cùng version, tăng revision |
| Evidence/source binding | Evidence usable đúng tenant/version; repository-bound phải có persisted target/ref/config/capturedAt và SHA hợp lệ |
| ETag/idempotency | Strong If-Match; thiếu 428, stale 412; key/revision/note không khớp trả 409; exact replay giữ response/ETag gốc |
| Persistence/audit | JPA/Flyway/RLS; version/submit receipt/response snapshot/audit cùng commit hoặc rollback |

Read transaction đặt tenant RLS, đọc version/scope và kiểm quyền rồi đóng trước
HTTP S01. Sau fresh ALLOW, write transaction khóa version và scope, kiểm lại quyền
và action/scope của decision. Replay được xét trước state/revision mới, nhưng
vẫn phải qua authority hiện hành. Request mới kiểm Draft/evidence/binding trước write.

Audit ghi actor, submission ID, revision/stage trước-sau, evidence refs, source binding,
note, correlation và fresh decision; không ghi JWT hoặc workload credential.

## Giới hạn tích hợp và tác động runtime

| Phần | Hiện trạng | Tác động / điều kiện hoàn tất |
| --- | --- | --- |
| S01 → S02 repository binding | S01 V1–V9 yêu cầu grant có verification_source S02, verified_binding_revision và binding ACTIVE đúng scope/revision. Chưa có S02 runtime/connection thật được cấu hình cho môi trường kiểm thử này | API-038 loại repository không hiệu lực; mất các repository phù hợp thì loại DOCUMENT_* và Submit/replay có thể bị 403 FORBIDDEN_SCOPE trước fresh |
| Fresh lookup | API-039 DENY khi binding stale/inactive; authority unavailable trả 503 khi cần lookup | S04 giữ fail-closed; không cache ALLOW hoặc thay bằng API-038 snapshot cũ |
| Repository-free | Fresh DOCUMENT_AUTHOR chưa hỗ trợ document không có repository | Nếu qua được kiểm quyền ban đầu thì request/replay trả 503 AUTHORIZATION_UNAVAILABLE; nếu Document permission đã bị API-038 loại thì 403. Cần chốt contract S01–S04 |
| Revocation | S01 evaluation và commit S04 là hai thời điểm | Chưa có atomic revocation guarantee xuyên service; phải kiểm race và recheck scope theo contract |
| Deployment/nghiệm thu | Chưa có lượt live với actor/grant/connection thật sau đồng bộ; remote CI/reviewer/QA chưa xác minh | Chưa xác nhận live Submit/resubmit/replay hoặc Golden Flow |

Submit kiểm **persisted** source binding và evidence, không gọi API-070 kiểm SHA
hiện hành. Source-currentness tại các transition downstream không được tính thành
capability đã triển khai trong API-113.

Lỗi user authentication trả 401 UNAUTHENTICATED; fresh DENY hoặc thiếu scope trả
403 FORBIDDEN_SCOPE; workload/assertion/config/upstream unavailable trả
503 AUTHORIZATION_UNAVAILABLE. Các nhánh lỗi không được ghi partial state/receipt/audit.

## Cấu hình và điều kiện vận hành

- API-038 dùng `S01_SUBMIT_ACCESS_CONTEXT_URI`, `S04_SUBMIT_ALLOW_INSECURE_HTTP`.
- Shared fresh dùng `S01_AUTHORIZATION_SERVICE_TOKEN_URI`,
  `S01_AUTHORIZATION_EVALUATION_URI`, `S04_AUTHORIZATION_WORKLOAD_SECRET_PATH`,
  `S04_AUTHORIZATION_ALLOW_INSECURE_HTTP`; ánh xạ `livingdocs.authorization.*`.
  Alias Review cũ là fallback; namespace chung được ưu tiên, kể cả explicit false.
- Cấu hình workload s04, audience/operation/action/resource allowlist và credential
  ngoài Git. S04 không giữ private key của S01; HTTPS mặc định, HTTP local phải bật tường minh.
- S01 cần binding URL tới S02 thật; S02 xác minh Service JWT và đọc connection canonical.
  Grant VERIFIED cũ/OPERATOR_ATTESTED không tự trở thành effective.
- DB cũ cần backup, bootstrap HTTP writer role trước V7 rồi để Flyway áp các version
  còn thiếu tới V9 theo runbook S01. Không sửa migration đã áp dụng hoặc reset volume.
- Nghiệm thu cần request qua Gateway với Draft/evidence/binding thật, kiểm Submit,
  resubmit, replay, restart, revoked/stale scope và lỗi upstream qua DB readback.

[Collection API-113](../../tests/postman/liv143-submit.postman_collection.json)
và `scripts/test_api113_s01_integration.py` là artifacts kiểm thử hiện hữu.
Runner dùng SQL authority/grant fixtures và giả định trước S01 V9; chưa phù hợp
để nghiệm thu live integration sau đồng bộ. Không dùng controlled receiver thay S02
để kết luận tích hợp thật.

## Kiểm chứng

| Kiểm tra | Bằng chứng | Phạm vi kết luận |
| --- | --- | --- |
| Maven S04 sau đồng bộ | 102 tests PASS, 0 failure/error/skip; BUILD SUCCESS, 30/11/2026 22:33:38 UTC+7; target/liv143-s01-v9-verify-complete.log | Component/regression với PostgreSQL và authority test doubles có sẵn; không phải S02 live integration |
| OpenAPI/Gateway | 6 specs hợp lệ; 122 catalog APIs / 99 exact public method-path / 23 route groups | Static contract/routing, không chứng minh authority/source runtime |
| Compose | config --quiet PASS với profiles services/gateway | Chỉ validate cấu hình; chưa deploy hoặc nâng DB ứng dụng |
| Live Gateway/S01/S02/S04 | BLOCKED | Thiếu S02 runtime/configuration/connection và real grant evidence |
| Newman lịch sử | 34 requests / 60 assertions, 36 runner checks PASS; 27/11/2026 17:57:47 UTC+7 | S01/Gateway/S04 với controlled SQL authority setup trước S01 V9; không dùng thay evidence live hiện tại |
| Remote CI / reviewer / QA | Chưa xác minh | Gate riêng trước merge/nghiệm thu |

Component tests ghim cả namespace shared và alias Review vào authority test server
hiện hữu để không phụ thuộc cấu hình authority trong .env của máy chạy.
Cấu hình này không thay đổi runtime authorization hoặc thêm S02 test receiver.

Lệnh regression từ `backend/document-governance-service`:

```powershell
mvn -B -ntp verify
```

[Manifest](LIV-143-test-evidence.json) ghi hiện trạng ở `s01DevelopIntegration`;
các section trước là lịch sử. Log/JAR trong target không được commit.

## Đối chiếu Master Decision

| Yêu cầu | Hiện trạng |
| --- | --- |
| LD-D02/03/06 | Layered Service interface/implementation, typed DTO, MapStruct và JPA đã có |
| LD-D04/05 | Flyway validate, transaction-local RLS, locking/rollback tests |
| LD-D10 | Client JWT/API-038/Service JWT/API-039 production đã có; live chain sau đồng bộ chưa hoàn tất |
| LD-D11/12 | SuccessResponse, RFC 9457, strong ETag và contract tests; không suy ra global Gateway error conformance |
| LD-D17 | Component/static evidence được tách khỏi live integration còn thiếu |

## Nguồn và độ tin cậy

| Nguồn | Tác giả / thời gian / nơi đăng | Giá trị và giới hạn |
| --- | --- | --- |
| [LIV-143](https://huutiense25.atlassian.net/browse/LIV-143) | Jira LivingDocsPro; reporter HAI NGUYEN XUAN; updated 22/11/2026 20:23:23 UTC+7; đọc 30/11 | Scope Submit/state/audit, restart, scope/evidence/ETag và retry; reporter không xác minh tác giả mọi sửa description; In Progress không là evidence PASS |
| [S01 OpenAPI](../../contracts/openapi/s01-identity.yaml), [S04 OpenAPI](../../contracts/openapi/s04-document.yaml) | Repository tại merge f5349fe; đối chiếu code 30/11 | Wire contract; YAML không chứng minh runtime |
| [PR #37](https://github.com/huutienSE/LivingDocs/pull/37), [PR #38](https://github.com/huutienSE/LivingDocs/pull/38) | GitHub; develop merge 2efd43e do Huynh Pham Huu Tien qua GitHub, 30/11/2026 03:39:29 UTC+7 | S01 grant/onboarding baseline; chưa xác nhận live S04 integration |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md), [Standards v3](../engineering/LivingDocs_Backend_Engineering_Standards_v3.md) | Repository nội bộ; Master snapshot 13/11, Git author huutienSE tại e32b1c3 ngày 14/11; đối chiếu 30/11 | Kiến trúc, guards và evidence; giữ nguyên file, không thay approved contract |
| [Grant runbook](authorization/LIV-162-pr3-grant-lifecycle.md), [onboarding runbook](authorization/LIV-163-pr4-onboarding-admin.md) | Tài liệu S01 nhận từ develop, đọc 30/11 | Migration/config và dependency; kết quả service khác không thay nghiệm thu API-113 |
