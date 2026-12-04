# LIV-147 — API-117 Read Review Comments

Người rà soát và tổng hợp: Codex.
Ngày kiểm chứng: **01/12/2026, Asia/Bangkok (UTC+7)**.
Nhánh: `feature/LIV-147-s04-review-comments-read`.
Baseline develop: `2efd43eeaa35282a57d779f7f5557a8b6129f0fb`.

## Hành vi API

`GET /api/v1/document-versions/{versionId}/review-comments?page=0&size=20`

Trả `SuccessResponse<ReviewCommentList>`, code `REVIEW_COMMENTS_LOADED`.
Data gồm versionId, items, page, size, totalElements.

| Field item | Dữ liệu |
| --- | --- |
| id | UUID comment đã lưu |
| versionId | Document Version sở hữu comment |
| actorIdentityId | UUID người gửi đã lưu |
| sectionRef | Tham chiếu section lịch sử nguyên văn, nullable |
| message | Nội dung phản hồi nguyên văn |
| createdAt | Thời điểm tạo đã lưu |

Đọc bảng canonical `document.review_comments`, sort tăng dần `(createdAt,id)`.
Page bắt đầu 0; size mặc định 20, max 100. Empty list hoặc page vượt cuối trả 200
với totalElements đúng scope. Offset không vượt Integer.MAX_VALUE.
Phân trang ổn định trên tập dữ liệu không đổi; không giữ snapshot xuyên nhiều request
khi có ghi mới đồng thời.

GET giữ nguyên comment, sectionRef, actor và thời gian qua các vòng review.
GET không ghi audit/comment hoặc đổi version state/revision/content.

## Section và anchor

`sectionRef` là opaque historical reference. Khi nội dung thay đổi, section đổi tên
hoặc bị xóa, API vẫn trả reference đã lưu; không tự tìm vị trí mới hoặc bỏ comment.
Reference null giữ null. API chưa có dữ liệu về anchor revision, current validity
hoặc phân loại comment/request-change, nên không trả các thuộc tính này.

Consumer cần hiển thị reference lịch sử; reference không xác nhận vị trí tương ứng
trong nội dung hiện tại. Schema/versioning anchor và classification bổ sung cần
contract thống nhất với writer. Hành vi hiện tại không yêu cầu thuật toán tự remap.

## Auth và transaction

```text
JWT S01 → Gateway verify → S04 verify độc lập
  → API-038 access context
      → S01 xác minh repository binding qua S02
  → DocumentReadPolicy → exact tenant/workspace/repository
  → read-only transaction + RLS → scoped JPA query/count → mapper
```

Cần DOCUMENT_READ + WORKSPACE_VIEW trong cùng workspace grant.
Repository-bound version cần repository trong chính grant đó; repository-free cần
đúng workspace. Không bắt buộc Staff role, không thêm document ACL riêng.
JWT được kiểm chữ ký, issuer, audience, expiry và Identity subject.
Actor/tenant/role từ query hoặc header client không cấp quyền truy cập.

API-038 được gọi trước transaction DB; correlation ID hợp lệ được truyền tiếp.
GET không gọi fresh API-039, Service JWT issuance hoặc trực tiếp S02 source validation.
Dữ liệu và count đọc trong cùng read-only REPEATABLE_READ transaction.
Tenant context và statement timeout là transaction-local trên cùng Hibernate connection.

S01 chỉ đưa repository grant hiệu lực vào access context khi binding S02 ACTIVE,
đúng tenant/workspace/repository và đúng verified binding revision.
Khi workspace không còn repository hiệu lực, S01 loại DOCUMENT_*;
API-038 có thể trả 200 nhưng thiếu DOCUMENT_READ. Không còn grant đọc đủ quyền trả 403;
vẫn có grant đọc khác nhưng resource ngoài scope trả 404.
Quyền DOCUMENT_READ cho workspace repository-free không có repository grant hiệu lực
cần S01/Owner chốt coverage.

| HTTP | Trường hợp |
| --- | --- |
| 200 | Scoped comments hoặc danh sách rỗng |
| 400 | UUID/query sai, tham số lạ/trùng/rỗng, page/size/offset không hợp lệ |
| 401 | JWT thiếu/sai hoặc S01 từ chối authentication |
| 403 | Thiếu quyền đọc |
| 404 | Version không tồn tại hoặc ngoài tenant/workspace/repository scope |
| 405 / 406 | Method hoặc Accept không được hỗ trợ |
| 500 | Persistence/query timeout |
| 503 | API-038 unavailable hoặc malformed |

Success có Cache-Control no-store và X-Correlation-ID.
Lỗi RFC 9457 application/problem+json, stable code/correlationId, không lộ SQL hoặc credential.

## Persistence và cấu hình

Controller → Service interface/implementation → Spring Data JPA → PostgreSQL.
DTO class/private fields, MapStruct strict mapping, không trả Entity/internal grants.
Tái sử dụng bảng review_comments, tenant FK/RLS và timeline index của V1.
Không thêm migration/cột; **7 migrations, 13 bảng RLS**.

| Biến môi trường | Mặc định |
| --- | --- |
| S04_REVIEW_COMMENTS_DEFAULT_PAGE_SIZE | 20 |
| S04_REVIEW_COMMENTS_MAX_PAGE_SIZE | 100 |
| S04_REVIEW_COMMENTS_QUERY_TIMEOUT_MS | 2000 |

Các giá trị dương, default size không vượt max; timeout tính theo mỗi câu lệnh DB.
Compose forward ba biến comments và shared read URI/transport flag.
Gateway có GET allowlist; canonical OpenAPI/runtime Springdoc có schema cụ thể.
Inventory API-117 giữ IN_PROGRESS.

## Kiểm chứng ngày 01/12/2026

| Kiểm tra | Kết quả | Bằng chứng |
| --- | --- | --- |
| S04 `mvn -B -ntp verify` | **PASS 168 tests, 0 failure/error/skip**, build JAR 14:35:28 UTC+7 | `backend/document-governance-service/target/liv147-s01-v9-verify.log` |
| Comments suites | **15 tests**: API integration 13, mapper 1, restart 1; nằm trong tổng 168 | Surefire/log lượt verify |
| Canonical OpenAPI | **PASS 6 YAML specifications** | openapi-spec-validator |
| Gateway routes | **PASS 122 catalogued APIs, 99 exact method/path, 23 groups; no internal exposure** | `scripts/validate_gateway_openapi.py`, kiểm tĩnh |
| Compose | **PASS** ba comments overrides và shared read URI/explicit false | S04 environment trong Compose JSON |
| Gateway → S01 hiện tại → S02 → S04 | **BLOCKED** | Chưa có endpoint/credential reference/repository connection S02 thật được xác minh cho môi trường kiểm thử |
| FE / remote CI / Owner acceptance | **Chưa có bằng chứng nghiệm thu** | Cần FE acceptance, remote CI và Owner review |

Component tests dùng PostgreSQL/RLS thật, signing authority và API-038 test-only.
Bao phủ empty list, actor/time/message/nullable section, timestamp tie/paging,
wrong version/tenant/workspace/repository, non-Staff có quyền đọc, JWT/authority errors,
RLS pool reuse, timeout/recovery, PUT/media errors, schema parity,
anchor giữ nguyên sau content edit, GET không ghi dữ liệu và application restart.

Collection: [liv147-review-comments.postman_collection.json](../../tests/postman/liv147-review-comments.postman_collection.json).
Runner: [test_api117_s01_integration.py](../../scripts/test_api117_s01_integration.py).
Runner dùng harness có SQL grants OPERATOR_ATTESTED, chưa hỗ trợ verified binding
lifecycle S01 hiện tại. Điều kiện chạy toàn tuyến: S02 khả dụng và grant được cấp/xác minh
qua lifecycle S01.

Kết quả baseline cũ ngày 30/11: 13 runner checks, 25 requests / 68 assertions PASS;
`target/api117-20261130-integration.json`, `target/liv147-20261130-integration.log`.
Setup comments/content/grants bằng SQL. Chưa chạy lại Newman trên baseline hiện tại.

## Đối chiếu yêu cầu và giới hạn

| Yêu cầu LIV-147 | Triển khai / phần còn chờ |
| --- | --- |
| Đọc comments đúng version/section/actor/time | Typed GET đọc canonical S04, giữ nguyên dữ liệu đã lưu |
| API-118 tạo → API-117 đọc → restart | API-118 là dependency writer; nhánh này chỉ có GET. Chưa có evidence chuỗi này trên baseline S01/S02 hiện tại |
| Anchor cũ khi content đổi | Giữ reference lịch sử, có component regression; không trả current-anchor validity |
| Classification | DB chưa lưu loại comment/request-change; cần contract writer/consumer nếu bổ sung |
| Paging/empty/wrong version | Stable createdAt/id, SQL tenant/version scope, component coverage |
| Restart/permission/GET không mutate | Có component/API/PostgreSQL evidence; toàn tuyến hiện chờ S02 binding |
| S01 → S02 binding | Cần endpoint, service authentication/credential reference, repository connection thật và grant ACTIVE/VERIFIED đúng revision; kiểm revoke/inactive/unavailable |
| Repository-free | S04 có workspace policy; quyền DOCUMENT_READ upstream khi không có repository grant hiệu lực cần S01/Owner chốt |
| Contract/FE/CI/review | Chờ Owner/consumer nghiệm thu DTO/anchor và FE acceptance, remote CI/review theo DoD |
| AI/authoring/source pipeline | GET đọc comments đã persist, không trực tiếp gọi các pipeline này |

## Nguồn đối chiếu

| Nguồn | Phiên bản / tác giả / thời gian | Nội dung áp dụng |
| --- | --- | --- |
| [LIV-147](https://huutiense25.atlassian.net/browse/LIV-147) | Jira; reporter/assignee HAI NGUYEN XUAN; updated 23/11/2026 14:49:39 UTC+7; đọc lại 01/12 | Scope/AC, In Progress |
| [LD-API-001](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=11337744&pageVersion=2) | Owner TIỀN HUỲNH PHẠM HỮU; v2/catalog v0.4, 24/10/2026 14:57:37 UTC | API-117, ReviewCommentList, DOCUMENT_SCOPE |
| [SRS](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3702801&pageVersion=3) / [URS](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3702793&pageVersion=3) | Cùng Owner, v3; 19/10/2026 19:10:36 / 18:49:10 UTC | FR/UR-REV-007 feedback theo section |
| [Data Analysis](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=11305029&pageVersion=2) / [Logical ERD](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=11305037&pageVersion=2) | Cùng Owner, v2; 25/10/2026 01:14:54 / 01:15:41 UTC | Candidate REVIEW_COMMENT: version, actor, sectionRef nullable, message, time |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md) | Repository snapshot 13/11/2026; Project Owner/Leader sở hữu quyết định | LD-D02–06, D10–12, D17: layer/JPA/Flyway/RLS/DTO, auth, envelope/Problem, test boundaries |
| [S04 OpenAPI](../../contracts/openapi/s04-document.yaml), S01/S04 source | Develop `2efd43e`, nhánh LIV-147 | Schema, access context/binding behavior, DocumentReadPolicy và comments use case |
| [Gitflow](../gitflow.md), [Flow 1](flow1/README.md) | Repository/local | API-117 ↔ LIV-147, branch scope và kiểm chứng |

Tác giả/phiên bản Confluence được xác minh qua Atlassian ngày 01/12/2026.
Các tài liệu candidate còn chờ phê duyệt contract. Kết quả test được ghi nhận tại môi trường local.
Master Decision giữ nguyên blob `938096139242e80ea5ec3147ab0434fda3bce538`.
