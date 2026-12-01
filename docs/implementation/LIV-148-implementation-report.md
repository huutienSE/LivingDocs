# LIV-148 — API-118 Add Review Feedback

Người rà soát và tổng hợp: Codex.
Ngày kiểm chứng: **01/12/2026, Asia/Bangkok (UTC+7)**.
Nhánh: `feature/LIV-148-s04-review-comments-create`.
Baseline develop: `2efd43eeaa35282a57d779f7f5557a8b6129f0fb`.

## Hành vi API

`POST /api/v1/document-versions/{versionId}/review-comments`

```json
{
  "sectionRef": "old:auth#v1",
  "message": "Please clarify authentication"
}
```

Lưu feedback khi version ở `IN_REVIEW / STAFF_REVIEW`.
Comment/request-change không đổi workflow, state, review stage hoặc version revision.
Return/PASS là operation riêng của API-120.

| Field | Validation |
| --- | --- |
| message | JSON string bắt buộc, nonblank, tối đa 10.000 ký tự theo Java validation, không NUL; giữ nguyên nội dung/khoảng trắng |
| sectionRef | Có thể thiếu/null; nếu có phải là JSON string nonblank, tối đa 255 ký tự, không NUL; giữ nguyên reference |
| actor/time/type/decision/tenant | Không phải input; unknown fields bị từ chối. Actor lấy từ authenticated identity, thời gian do server tạo |

201 trả `SuccessResponse<ReviewCommentView>`, code `REVIEW_COMMENT_CREATED`,
Cache-Control no-store và correlation header.
Item gồm id, versionId, actorIdentityId, sectionRef nullable, message, createdAt.
Thời gian chuẩn hóa microsecond để response tạo/đọc khớp PostgreSQL.

Budget 10.000 ký tự là giới hạn implementation trong DTO/OpenAPI.
sectionRef là opaque historical reference, không kiểm section tồn tại trong nội dung,
không tự remap hoặc trả current-anchor validity. DB chưa lưu classification comment/request-change.

Không có idempotency hoặc If-Match cho feedback. Mỗi POST thành công tạo comment mới;
client cần xác định kết quả request trước khi retry để tránh duplicate.

## Authorization và tích hợp S01

```text
JWT S01 → Gateway verify → S04 verify độc lập
  → S01 API-038 access context
      → S02 xác minh repository binding
  → STAFF + DOCUMENT_STAFF_REVIEW cùng workspace grant
  → tenant/workspace/repository scope
  → transaction + version lock → state guard → comment + audit
```

JWT được kiểm signature/issuer/audience/expiry và Identity subject.
API-038 hoàn tất trước DB transaction; subject phải khớp identity.
Không lấy actor/tenant/role do client tự khai. Correlation ID hợp lệ được truyền tiếp sang S01.

Repository-bound version cần repository trong chính workspace grant có quyền.
Repository-free vẫn cần đúng workspace.
API-118 dùng quyền ghi DOCUMENT_STAFF_REVIEW; API-117 readback áp quyền đọc riêng.

S01 chỉ đưa repository grant hiệu lực vào access context khi binding S02 ACTIVE,
đúng tenant/workspace/repository và đúng verified binding revision.
Khi workspace không còn repository hiệu lực, S01 loại DOCUMENT_*.
Không còn grant Staff đủ quyền thì API-118 trả 403; có grant ghi khác nhưng resource
ngoài scope thì trả 404. Quyền cho workspace repository-free không có repository grant
hiệu lực cần S01/Owner chốt coverage.

Feedback không gọi fresh API-039, Service JWT issuance hoặc trực tiếp S02 source validation.
API-038 được gọi mỗi request; quyền S01 không bị đóng băng trong suốt transaction S04.

## Transaction, audit và persistence

Service interface/implementation sở hữu transaction.
Đặt tenant RLS và statement timeout transaction-local trên cùng Hibernate connection.
Khóa version FOR UPDATE, document/collection FOR SHARE; sau khi có khóa kiểm lại
state/stage, serialize với PASS/RETURN và giữ scope ổn định.

JPA saveAndFlush comment và audit trong cùng transaction.
Audit lỗi thì comment đã flush cũng rollback.
Chỉ append `review_comments` và `document_audits`;
không đổi content, creator/editor, decision, evidence refs hoặc submission.

Audit action REVIEW_COMMENT_CREATED lưu actor, scope, source SHA đã có,
commentId, sectionRef, correlationId, stage/revision trước–sau bằng nhau,
thời điểm khớp comment. Message/token không được sao chép vào audit metadata.
Source SHA trong audit là snapshot, không phải kết quả kiểm current source.

Tái sử dụng schema V1, append-only runtime privileges và RLS.
Không thêm migration: **7 migrations, 13 bảng RLS**.
DTO class/private fields, MapStruct strict, Spring Data JPA; không cross-service SQL.

Timeout dùng `S04_REVIEW_COMMENTS_QUERY_TIMEOUT_MS`, mặc định 2000ms mỗi câu lệnh DB,
giá trị dương, Compose có forward.
Shared read authority dùng `S01_READ_ACCESS_CONTEXT_URI` và `S04_READ_ALLOW_INSECURE_HTTP`.
Gateway route và canonical/runtime OpenAPI có POST API-118, inventory IN_PROGRESS.

| HTTP | Trường hợp |
| --- | --- |
| 201 | Comment và audit cùng commit |
| 400 | JSON/field/type/query/version ID không hợp lệ, quá budget hoặc unknown fields |
| 401 | JWT thiếu/sai hoặc S01 authentication denied |
| 403 | Thiếu Staff hoặc DOCUMENT_STAFF_REVIEW trong cùng grant |
| 404 | Version không tồn tại hoặc ngoài tenant/workspace/repository scope |
| 409 | Không ở IN_REVIEW / STAFF_REVIEW |
| 405 / 406 / 415 | Method / Accept / request media type không hỗ trợ |
| 500 | Persistence, lock/query timeout; transaction rollback |
| 503 | S01 unavailable/malformed |

Lỗi RFC 9457 application/problem+json có stable code/correlationId, không lộ SQL hoặc credential.

## Kiểm chứng ngày 01/12/2026

| Kiểm tra | Kết quả | Bằng chứng |
| --- | --- | --- |
| S04 `mvn -B -ntp verify` | **PASS 183 tests, 0 failure/error/skip**, build JAR 14:43:18 UTC+7 | `backend/document-governance-service/target/liv148-s01-v9-verify.log` |
| API-118 suites | **15 tests**: API integration 13, restart 1, policy 1; nằm trong tổng 183 | Surefire/log lượt verify |
| Canonical OpenAPI | **PASS 6 YAML specifications** | openapi-spec-validator |
| Gateway routes | **PASS 122 catalogued APIs, 99 exact method/path, 23 groups; no internal exposure** | `scripts/validate_gateway_openapi.py`, kiểm tĩnh |
| Compose | **PASS** comments budget/timeout và shared authority overrides | S04 environment trong Compose JSON |
| Gateway → S01 hiện tại → S02 → S04 | **BLOCKED** | Chưa có endpoint/credential reference/repository connection S02 thật được xác minh cho môi trường kiểm thử |
| FE / remote CI / Owner acceptance | **Chưa có bằng chứng nghiệm thu** | Cần FE acceptance, remote CI và Owner review |

Component tests dùng HTTP/PostgreSQL/RLS thật, JWT ký test key và S01 test authority.
Bao phủ payload/type/unknown fields/budget/NUL/Unicode whitespace, server-derived actor/time,
scope/permissions cùng grant, repository-free, state gate, audit failure rollback,
runtime role cấm UPDATE/DELETE, lock timeout/recovery, chờ khóa rồi chặn comment khi review kết thúc,
JWT/authority/media errors, runtime/canonical parity và API-118 tạo → API-117 đọc → restart → đọc.

Collection: [liv148-review-comments-create.postman_collection.json](../../tests/postman/liv148-review-comments-create.postman_collection.json).
Runner: [test_api118_s01_integration.py](../../scripts/test_api118_s01_integration.py).
Runner hiện dùng harness với grants SQL OPERATOR_ATTESTED, chưa hỗ trợ verified binding
lifecycle S01 hiện tại. Điều kiện chạy toàn tuyến: S02 khả dụng và grant được cấp/xác minh qua lifecycle S01.

Kết quả baseline cũ ngày 30/11: **19 runner checks, 37 requests / 154 assertions PASS**;
`target/api118-20261130-integration.json`, `target/liv148-20261130-integration.log`.
Comments tạo qua API-118; setup quyền/Draft/content bằng SQL.
Chưa chạy lại Newman trên baseline hiện tại.

## Giới hạn và điều kiện hoàn tất

| Yêu cầu / phần chờ | Hiện trạng / điều kiện |
| --- | --- |
| Staff tạo feedback đúng version/section/actor/time | Typed POST, actor/time server-derived; sectionRef chỉ kiểm kiểu/giới hạn, không chứng nhận section tồn tại |
| Atomic comment/audit | Có PostgreSQL fault-injection rollback và lock/state regression |
| API-117 readback và restart | Có component create/read/restart coverage; toàn tuyến baseline mới chờ S01/S02 |
| Request-change workflow | Implementation là feedback-only, không transition ngầm; Owner/PO acceptance cho policy còn pending |
| S01 → S02 binding | Cần endpoint, service authentication/credential reference, repository connection thật và grant ACTIVE/VERIFIED đúng revision; kiểm revoke/inactive/unavailable |
| Repository-free | Workspace policy có trong S04; quyền DOCUMENT_* upstream khi không có repository grant hiệu lực cần S01/Owner chốt |
| Anchor/classification | Reference lịch sử; schema anchor revision/current validity hoặc type bổ sung cần contract writer/consumer |
| FE / contract / CI / review | Chờ consumer/Owner nghiệm thu DTO/policy, FE acceptance và remote CI/review theo DoD |
| AI/authoring/source pipeline | Không trực tiếp tham gia POST feedback; chưa có evidence các pipeline này trong phạm vi API-118 |
| Retry | Chưa có idempotency; response mất sau commit có thể khiến retry tạo duplicate |

## Nguồn và mức xác thực

| Nguồn | Tác giả / phiên bản / thời gian / nơi đăng | Nội dung áp dụng |
| --- | --- | --- |
| [LIV-148](https://huutiense25.atlassian.net/browse/LIV-148) | Jira; reporter/assignee HAI NGUYEN XUAN; updated 23/11/2026 14:48:04 UTC+7; đọc lại 01/12 | Scope/AC, atomic audit, create/read/restart, policy request-change; In Progress |
| [LD-API-001](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=11337744&pageVersion=2) | Owner TIỀN HUỲNH PHẠM HỮU; v2/catalog v0.4, 24/10/2026 14:57:37 UTC; Confluence LPKB | API-118, STAFF_SCOPE, ReviewCommentCreate → ReviewCommentView |
| [SRS](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3702801&pageVersion=3) | Cùng Owner; v3, 19/10/2026 19:10:36 UTC; Confluence LPKB | FR-REV-007 phản hồi theo section |
| [REQ-05 State Models](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3702785&pageVersion=5) | Cùng Owner; v5, 19/10/2026 18:36:04 UTC; Confluence LPKB | Workflow/state và ranh giới feedback với transition |
| [Logical ERD](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=11305037&pageVersion=2) | Cùng Owner; v2, 25/10/2026 01:15:41 UTC; Confluence LPKB | Candidate REVIEW_COMMENT: version/actor/sectionRef?/message/time |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md) | Repository snapshot 13/11/2026; Project Owner/Leader sở hữu quyết định | LD-D02–06, D10–12, D17: layer/JPA/Flyway/RLS/DTO, auth/envelope/Problem, test boundaries |
| [S04 OpenAPI](../../contracts/openapi/s04-document.yaml), S01/S04 source | Develop `2efd43e`, nhánh LIV-148 | Scope, state guard, access-context binding, mapper/persistence và contract |
| [Gitflow](../gitflow.md), [Flow 1](flow1/README.md) | Repository/local | API-118 ↔ LIV-148 và branch scope |

Tác giả/phiên bản Confluence được xác minh qua Atlassian ngày 01/12/2026.
Tài liệu candidate còn chờ phê duyệt contract; kết quả test được ghi nhận tại môi trường local.
Master Decision giữ nguyên blob `938096139242e80ea5ec3147ab0434fda3bce538`.
