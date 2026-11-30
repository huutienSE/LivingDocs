# LIV-118 — API-120 Staff Decision

**Tác giả:** Codex. **Cập nhật:** 30/11/2026, UTC+7.
**Nhánh:** `feature/LIV-118-s04-review-state-persistence`.
**Trạng thái:** implementation và component regression đã có; tích hợp live S01/S02/S04 **BLOCKED**.

## Phạm vi và trạng thái code

`POST /api/v1/document-versions/{versionId}/staff-decisions` xử lý Staff PASS và
RETURN_FOR_REVISION, lưu trạng thái và audit trong DB canonical S04.

Nhánh đã nhận `develop` tại `2efd43eeaa35282a57d779f7f5557a8b6129f0fb` bằng merge
`bdd09c0`. Thay đổi đầu vào gồm repository grant lifecycle và tenant/workspace
administration của S01. Đồng bộ code không xác nhận tích hợp live đã hoàn tất.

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

## Giới hạn tích hợp và tác động runtime

| Phần chờ tích hợp | Hiện trạng | Tác động / điều kiện hoàn tất |
| --- | --- | --- |
| S01 → S02 repository binding | S01 mới yêu cầu grant có verification_source S02, verified_binding_revision và binding ACTIVE đúng scope/revision. Receiver S02 chưa nằm trong develop; môi trường live chưa được cấu hình | API-038 loại repository không hiệu lực; không còn repository phù hợp thì loại DOCUMENT_* và API-120 có thể trả 403 trước fresh. API-039 DENY khi binding stale/inactive, 503 khi cần lookup nhưng authority unavailable. Cần S02 thật và connection/grant hợp lệ |
| S04 → S02 source validation | SourceReviewValidator hiện là integration port; chưa có HTTP adapter production | PASS repository-bound sau fresh ALLOW trả 503 SOURCE_VALIDATION_UNAVAILABLE. Cần Service JWT source:validate, API-070 và receipt đúng scope/target/SHA/config, còn hạn |
| Persisted source binding | Entity có target/ref/config provenance; legacy fields có thể null và chưa nối vào adapter API-070 | Phải dùng binding canonical của version; không suy target/config từ SHA hoặc dữ liệu browser |
| Repository-free | Fresh DOCUMENT_* chưa hỗ trợ document không gắn repository | Nếu đủ quyền ban đầu thì 503 AUTHORIZATION_UNAVAILABLE; nếu API-038 đã loại Document permission thì 403. Cần chốt contract S01–S04 trước khi mở positive path |
| Revocation | S01 evaluation và S04 commit là hai thời điểm | Không có atomic revocation guarantee xuyên service; cần kiểm chứng các race theo contract |
| Môi trường live | Chưa có endpoint S02, credential reference GitHub App và repository connection dùng thử được cấu hình trong môi trường hiện tại | Chưa kiểm chứng live PASS/RETURN/replay sau đồng bộ; không công bố Golden Flow hoặc task Done |

Binding xác nhận connection thuộc scope và còn hiệu lực; API-070 xác nhận source
SHA hiện hành. Fresh ALLOW không thay thế source validation.

## Điều kiện vận hành và nghiệm thu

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
live integration hiện tại. Không có receiver thay S02 trong implementation.

## Kiểm chứng

| Kiểm tra | Bằng chứng | Phạm vi kết luận |
| --- | --- | --- |
| S04 Maven verify | 91 tests PASS, 0 failure/error/skip; BUILD SUCCESS, 30/11/2026 21:54:16 UTC+7; target/liv118-s01-v9-verify.log | Component/regression với PostgreSQL và test doubles theo suite; không phải live S02 integration |
| OpenAPI/Gateway | 6 specs hợp lệ; 122 catalog APIs / 99 exact public method-path / 23 route groups | Static contract/routing; không chứng minh authorization/source runtime |
| Live S01/S02/S04 sau đồng bộ | BLOCKED | Chờ các dependency trong bảng giới hạn |
| Newman lịch sử | 38 requests / 75 assertions, 32 runner checks PASS; 26/11/2026 21:34:45 UTC+7 | S01/S04 và controlled authority setup trước S01 V9; không dùng làm evidence tích hợp live hiện tại |
| Remote CI / reviewer / QA / deployment | Chưa xác minh | Cần gate riêng trước merge/nghiệm thu |

Lệnh component regression từ `backend/document-governance-service`:

```powershell
mvn -B -ntp verify
```

[Manifest](LIV-118-test-evidence.json) ghi hiện trạng ở `s01DevelopIntegration`;
các section trước là evidence lịch sử. JAR/log trong target không được commit.

## Đối chiếu Master Decision

| Yêu cầu | Hiện trạng |
| --- | --- |
| LD-D02/03/06 — layered/JPA/DTO/mapper | Service interface/implementation, DTO class, MapStruct và JPA persistence đã có |
| LD-D04/05 — migration/tenant isolation | Flyway validate, transaction-local RLS, locking/rollback tests |
| LD-D10 — trusted authority/fresh | Client production đã có; live chain sau đồng bộ chưa hoàn tất |
| LD-D11/12 — HTTP contract | Typed success envelope, strong ETag, RFC 9457 và stable error codes |
| LD-D17 — real evidence | Component/static checks có evidence; live source/grant và current Newman chưa được nghiệm thu |

## Nguồn và độ tin cậy

| Nguồn | Tác giả / thời gian / nơi đăng | Giá trị và giới hạn |
| --- | --- | --- |
| [LIV-118](https://huutiense25.atlassian.net/browse/LIV-118) | Jira LivingDocsPro; reporter TIỀN HUỲNH PHẠM HỮU; updated 08/11/2026 15:55:36 UTC+7; đọc 30/11 | Scope state/decision/audit và restart/invalid mutation; status In Progress không là evidence PASS |
| [S01 OpenAPI](../../contracts/openapi/s01-identity.yaml), [API-120 OpenAPI](../../contracts/openapi/s04-document-review.yaml) | Repository tại merge bdd09c0; đối chiếu source 30/11 | Wire contract và implementation hiện hành; YAML không chứng minh live integration |
| [PR #37](https://github.com/huutienSE/LivingDocs/pull/37), [PR #38](https://github.com/huutienSE/LivingDocs/pull/38) | GitHub; develop merge 2efd43e do Huynh Pham Huu Tien qua GitHub, 30/11/2026 03:39:29 UTC+7 | S01 grant/onboarding baseline đã merge; chưa chứng minh S04 runtime |
| [S02 integration contract](https://github.com/huutienSE/LivingDocs/blob/cfc0b9e688a01715db3110fe303572db1c10c20d/docs/implementation/S02/Flow1-S01-S02-tich-hop-va-E2E.md) | Repository nhóm S02; commit cfc0b9e, Phan Văn Tiến, 28/11/2026 02:38:58 UTC+7; đọc 30/11 | Bằng chứng implementation receiver/contract ngoài develop; không là bằng chứng service đang chạy tại môi trường S04 |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md), [Standards v3](../engineering/LivingDocs_Backend_Engineering_Standards_v3.md) | Tài liệu nội bộ repository; Master snapshot 13/11, Git author huutienSE tại e32b1c3 ngày 14/11; đối chiếu 30/11 | Quy tắc kiến trúc, guards và evidence; giữ nguyên file, không thay approved contract |
| [Grant runbook](authorization/LIV-162-pr3-grant-lifecycle.md), [onboarding runbook](authorization/LIV-163-pr4-onboarding-admin.md) | Tài liệu S01 nhận từ develop, đọc 30/11 | Migration/configuration và dependency; kết quả của service khác không thay kiểm chứng API-120 |
