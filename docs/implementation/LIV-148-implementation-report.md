# LIV-148 — API-118 Add Review Feedback

Cập nhật: **30/11/2026, UTC+7**. Nhánh: `feature/LIV-148-s04-review-comments-create`;
nền API-117 `01608d1`, nhận một chiều bằng fast-forward từ nhánh đọc theo Flow 1.
Phần ghi API-118 được tách riêng khỏi commit đọc API-117.

## Phạm vi và quyết định triển khai

Người dùng chốt trong phiên ngày 29/11/2026: chỉ lưu feedback khi version đang
`IN_REVIEW / STAFF_REVIEW`; comment/request-change không đổi workflow; sectionRef
là chuỗi opaque tùy chọn/null, không tự remap hoặc khẳng định section tồn tại.
Không thêm trường phân loại khi DB và contract nguồn chưa định nghĩa.

Đây là quyết định triển khai được người giao việc xác nhận trong phiên, không
phải bằng chứng Owner đã publish contract mới hoặc nghiệm thu Jira. OpenAPI và
inventory giữ `IN_PROGRESS`, chưa ghi `IMPLEMENTED` hoặc chuyển task Done.

`POST /api/v1/document-versions/{versionId}/review-comments`

```json
{
  "sectionRef": "old:auth#v1",
  "message": "Please clarify authentication"
}
```

| Field | Quy tắc |
| --- | --- |
| message | JSON string bắt buộc, nonblank, tối đa 10.000 ký tự theo Java validation; không NUL; giữ nguyên khoảng trắng/nội dung |
| sectionRef | Có thể thiếu/null; nếu có phải là JSON string nonblank, tối đa 255 ký tự, không NUL; giữ nguyên reference |
| actor/time/type/decision/tenant | Không phải input; unknown fields bị từ chối. Actor từ authenticated identity và S01, time do server tạo |

201 trả `SuccessResponse<ReviewCommentView>` / `REVIEW_COMMENT_CREATED`,
`Cache-Control: no-store`, correlation header. Item có đúng id, versionId,
actorIdentityId, sectionRef nullable, message, createdAt. Thời gian được chuẩn hóa
microsecond trước khi lưu để response tạo và response đọc giống nhau.

10.000 ký tự là budget cục bộ được ghi rõ trong DTO/OpenAPI, không gán là con số
Owner quy định. Không nhận số/boolean rồi tự ép thành chuỗi.

## Authorization, transaction và dữ liệu

1. Gateway verify JWT; S04 verify độc lập signature/issuer/audience/expiry.
2. Shared S01 API-038 client resolve effective context; subject phải khớp identity.
   HTTP resolve hoàn tất trước khi mở DB transaction. Không tin actor/tenant/role
   client tự khai; không fallback quyền khi S01 lỗi.
3. Cần STAFF + DOCUMENT_STAFF_REVIEW trong cùng workspace grant, đúng tenant,
   workspace và repository nếu version repository-bound. Không ghép quyền từ các
   workspace khác nhau. Repository-free vẫn kiểm đúng workspace.
4. Transaction đặt tenant RLS và statement timeout trên connection Hibernate;
   khóa version `FOR UPDATE`, document/collection `FOR SHARE` để serialize với
   PASS/RETURN và giữ scope ổn định. Sau khi lấy khóa, kiểm lại trạng thái review.
5. JPA insert/flush comment và audit trong cùng transaction. Audit lỗi thì comment
   đã flush cũng rollback. Mapper giữ DTO/entity mapping; không tự viết persistence
   thay JPA, không join DB của service khác.

Chỉ append bảng `review_comments` và `document_audits`; không đổi state, stage,
revision, content, creator/editor, decision, evidence refs hoặc submission.
Audit action `REVIEW_COMMENT_CREATED`, actor, scope, source SHA hiện có, commentId,
sectionRef, correlation, stage/revision trước/sau bằng nhau, thời điểm khớp comment.
Không sao chép message hoặc token vào metadata. Source SHA này là snapshot hiện có,
không phải kết quả S02 source validation.

Không gọi API-039/Service JWT/S02 cho feedback-only. Đây không phải endpoint quyết
định workflow; API-120 vẫn chịu trách nhiệm Return/PASS và các guard tương ứng.
API-038 được gọi mỗi request; không bảo đảm một transaction phân tán đóng băng
quyền S01 trong suốt transaction S04.

Không có migration mới: schema V1 đã có các field/index/FK/RLS và quyền append-only
cần thiết. Runtime role chỉ SELECT/INSERT comment/audit, không UPDATE/DELETE.
Flyway vẫn 7 migrations; 13 business tables bật RLS.
Timeout dùng chung với API-117: `S04_REVIEW_COMMENTS_QUERY_TIMEOUT_MS`, mặc định
2000 ms cho mỗi câu lệnh DB, có validate giá trị dương và đã được Compose forward.

| HTTP | Trường hợp |
| --- | --- |
| 201 | Comment và audit cùng commit |
| 400 | JSON/field/type/query/version ID không hợp lệ, quá budget, unknown fields |
| 401 | JWT thiếu/sai hoặc S01 authentication denied |
| 403 | Thiếu Staff hoặc DOCUMENT_STAFF_REVIEW trong cùng grant |
| 404 | Version không có hoặc ngoài tenant/workspace/repository scope |
| 409 | Không ở IN_REVIEW / STAFF_REVIEW |
| 405 / 406 / 415 | Method / Accept / request media type không hỗ trợ |
| 500 | Persistence, lock/query timeout; không commit dở dang, không lộ SQL |
| 503 | S01 unavailable/malformed, fail closed |

## Đối chiếu Master Decision và Flow 1

| Yêu cầu | Đối chiếu code |
| --- | --- |
| Tách task đọc/ghi | API-117 thuộc commit nền LIV-147 đã push; API-118 chỉ thêm POST và các phần persistence/mapper/contract cần cho writer trên LIV-148 |
| Layer/JPA/DTO/MapStruct | Controller inject service interface; implementation sở hữu transaction; JpaRepository.saveAndFlush; typed DTO class và strict mapper |
| JWT/scope/RLS | Gateway và S04 verify JWT; API-038 context lấy trước DB transaction; Staff/permission cùng grant, exact resource scope, tenant RLS |
| Guard và audit atomic | Khóa version/scope trước state gate; chỉ append comment/audit, không đổi workflow/revision; rollback và concurrent completion có test |
| API-039/S02 theo protected action | Feedback-only không đổi workflow, không tự thêm protected transition; API-120 giữ fresh/source guards của chính nó. Không dùng comment để bypass PASS/RETURN |
| Typed success/error và kiểm chứng thật | 201 typed SuccessResponse, RFC 9457, canonical/runtime parity, DB negatives và Newman thật; không dùng fixture comments làm writer proof |

Không phát hiện lệch Master Decision trong phần writer đã chọn. File Master giữ
nguyên. Điểm Flow 1 ghi cần PO chốt request-change được giải quyết cho bản triển khai
này bằng lựa chọn feedback-only của người giao việc ngày 29/11; không tự nâng thành
quyết định Owner publish hoặc coi toàn Story đã nghiệm thu.

## Kiểm chứng

| Kiểm chứng | Kết quả / evidence |
| --- | --- |
| Full S04 verify/JAR | **183 tests PASS**, 0 failure/error/skip; BUILD SUCCESS trên nền API-117 đã tách; 30/11/2026 11:38:49 UTC+7; target/liv148-20261130-verify.log |
| API-118 riêng trong lượt full | **15 tests PASS**: HTTP/DB/contract (13), actual application restart (1), unit policy bao phủ mọi state/stage (1) |
| OpenAPI / inventory | **6 specs PASS**; **114 APIs / 91 public method-path / 19 route groups PASS** ngày 30/11; API-117 là nền đã commit, chỉ API-118 đổi sang IN_PROGRESS trong delta writer |
| Runner / collection syntax | Python AST và **37 JavaScript scripts PASS**; không có script bị bỏ qua bằng điều kiện |
| Gateway/S01/S04/PostgreSQL/Redis + Newman | **19 runner checks, 37 requests / 154 assertions PASS**, 0 failed/skipped assertions; 30/11/2026 11:39:04–11:40:48 UTC+7; target/api118-20261130-integration.json và target/liv148-20261130-integration.log |

Các tests thực thi bao gồm: text/null/opaque section đúng dữ liệu; JSON type và
unknown fields; giới hạn/NUL/khoảng trắng Unicode; server-derived actor/time;
không đổi revision/state; role/permission cùng grant; foreign tenant/workspace/repo;
repository-free scope; state guard; audit failure rollback comment đã flush;
runtime-role RLS và cấm UPDATE/DELETE; lock timeout/recovery; chờ khóa rồi chặn
comment sau khi review kết thúc; authentication/authority/media errors;
canonical/runtime OpenAPI parity; tạo qua API-118 và đọc qua API-117 sau restart.

Component tests dùng PostgreSQL/RLS/HTTP thật nhưng JWT ký test key và S01 fixture;
không dùng kết quả đó để tuyên bố đã tích hợp S01 thật. Lượt Newman riêng bên dưới
dùng S01 register/login/JWT/API-038 thật, Gateway/S04 thật và DB/Redis test riêng.

| Giai đoạn Newman | Requests / assertions | Kết quả |
| --- | --- | --- |
| Tạo feedback, API-117 đọc chính xác và negative payload/scope | 26 / 110 | PASS |
| Audit fault injection, rollback | 1 / 4 | PASS |
| Content đổi, restart S04, đọc lại | 1 / 4 | PASS |
| Return bằng API-120, chặn comment mới trong Draft | 3 / 12 | PASS |
| Thu hồi repository grant | 2 / 8 | PASS |
| Thu hồi Staff; Developer chỉ còn quyền đọc | 2 / 8 | PASS |
| S01 dừng, read/write fail closed | 2 / 8 | PASS |

36 Newman requests đi qua Gateway; một request kiểm media type 415 gọi S04 trực
tiếp. Runner còn kiểm JWT thiếu tại Gateway và JWT bị sửa tại S04. Ba comments của
version chính tạo bằng API-118; một comment ở version phụ được tạo qua API để
kiểm feedback vẫn hoạt động khi workload secret không hợp lệ, không gọi API-039.
Không INSERT comment bằng SQL. Actor thực được register/login tại S01; quyền và
Draft/content vẫn là controlled SQL fixtures, không chứng minh onboarding/authoring.

Sau content revision thay đổi, các fields của comment vẫn nguyên vẹn. Restart thực
process S04 và connection pool trên cùng DB vẫn trả chính xác dữ liệu trước restart.
Audit failure kiểm counts không đổi; chỉ API-120 Return mới đổi version về Draft.
Các request bị revoke/outage không thêm comment/audit. Container test đã được cleanup
và kiểm lại. JSON ghi 7 artifact hashes, đã đối chiếu khớp các file đã chạy.

| Artifact | SHA-256 |
| --- | --- |
| S04 JAR | d1713497794aec7290935f7bbbb93d333bb4b2cc69343d8014a48471a37467ee |
| Collection LIV-148 | 3cb8dfd81455d9f0e7a230805bbc22cbd1bb3cc072ff22d06c893dd7bbce2284 |
| Runner API-118 | d8d37f88569bb3d842274d4fac3a0316ca374dfa6d9bfbe5f5cc9ebe8e299a27 |

Log, JSON evidence, JAR và Surefire ở target/ bị ignore; không commit artifacts,
secret hoặc raw environment/Newman responses có credentials.

Lệnh từ `backend/document-governance-service`:

```powershell
mvn -B -ntp verify
```

Lệnh từ repository root, sau khi build JAR S01/S04/Gateway:

```powershell
python -X utf8 scripts/test_api118_s01_integration.py --newman-cli "$env:TEMP/livingdocs-newman/node_modules/newman/bin/newman.js"
```

[Collection](../../tests/postman/liv148-review-comments-create.postman_collection.json),
[runner](../../scripts/test_api118_s01_integration.py),
[API/DB/contract tests](../../backend/document-governance-service/src/test/java/com/livingdocs/document/ReviewCommentCreateApiIntegrationTest.java),
[restart test](../../backend/document-governance-service/src/test/java/com/livingdocs/document/ReviewCommentCreateRestartIntegrationTest.java).

## Giới hạn vận hành và nghiệm thu

| Acceptance Criteria LIV-148 | Đối chiếu |
| --- | --- |
| Staff tạo feedback đúng version/section/actor/time | Đã triển khai typed endpoint; sectionRef đúng kiểu/giới hạn, giữ nguyên; không chứng nhận section tồn tại |
| API-117 đọc lại và tồn tại sau restart | Component restart PASS; có runner Gateway create→read→restart→read |
| Payload/permission/scope invalid bị chặn | Negative HTTP/DB và collection; không lộ resource ngoài scope |
| Atomic comment/audit khi lỗi | Fault injection vào audit, comment đã flush rollback; có kiểm counts và recovery |
| Request-change có quyết định, không transition ngầm | Người giao việc chốt feedback-only trong phiên; state guard regression; Return chỉ qua API-120. Owner publish/acceptance vẫn pending |
| Unit/API/contract/PG/Newman | Có tests và runner nêu trên; không thay remote CI/review |
| Gateway/FE/Story DoD | Backend Gateway có runner riêng; FE, peer review và nghiệm thu Story chưa có evidence |

- Không có idempotency hoặc If-Match cho feedback-only; mỗi POST thành công tạo
  comment mới. Client không tự retry khi chưa biết request trước đã commit hay chưa.
- sectionRef chỉ được kiểm kiểu/độ dài/nonblank, không kiểm membership trong cấu
  trúc nội dung. Anchor bị đổi/xóa vẫn là reference lịch sử. Tự remap hoặc thiết kế
  anchor theo content revision không thuộc phương án đã chọn, không phải thuật toán
  bắt buộc còn thiếu của task. Không tuyên bố anchor hiện tại còn đúng.
- Không phân loại comment/request-change bằng enum hoặc suy từ message. Không có
  request-change transition ngầm; muốn đổi state phải gọi API-120 đúng contract.
- FE là giao diện web. Task yêu cầu phối hợp kiểm chứng tích hợp, không giao xây UI
  trong endpoint backend này; bằng chứng thao tác UI tạo/xem comment chưa có. Newman
  chứng minh flow HTTP/backend trong môi trường test riêng.
- Không triển khai S03/AI admission, pipeline sinh nội dung hoặc source validation
  S02. Fixtures nội dung/quyền/Draft không được tính là bằng chứng các service đó.
- Remote CI, peer review, Owner acceptance, deploy/HA chưa có evidence cho thay đổi
  writer này. API-117 đã có commit nền riêng; không sửa
  Jira/Confluence hoặc Master Decision.

## Nguồn và độ tin cậy

Chỉ dùng bản Confluence do **TIỀN HUỲNH PHẠM HỮU** publish; version author đã được
đối chiếu lại catalog/SRS/logical ERD ngày 30/11/2026. Các tài liệu candidate cung cấp định hướng/scope, không
thay quyết định contract hoặc bằng chứng runtime. Không dùng bản publish của người
khác để suy ra Owner đã phê duyệt.

| Nguồn | Tác giả / phiên bản / thời gian / nơi đăng | Giá trị và giới hạn |
| --- | --- | --- |
| [LIV-148](https://huutiense25.atlassian.net/browse/LIV-148) | Jira LivingDocsPro; reporter HAI NGUYEN XUAN; updated 23/11/2026 14:48:04 UTC+7, đọc lại 30/11; In Progress, 0 comments | Scope/AC writer, atomic audit, create→read/restart, yêu cầu chốt request-change. Reporter không chứng minh tác giả mọi sửa description |
| [LD-API-001](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=11337744&pageVersion=2) | v2/catalog v0.4; TIỀN HUỲNH PHẠM HỮU; 24/10/2026 14:57:37 UTC; Confluence LPKB | API-118, STAFF_SCOPE, ReviewCommentCreate→ReviewCommentView; candidate, không cung cấp schema hoàn tất |
| [REQ-07 SRS](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3702801&pageVersion=3) | v3; cùng Owner; 19/10/2026 19:10:36 UTC; Confluence LPKB | FR-REV-007 phản hồi theo section; không tự đồng nhất với Return |
| [Logical ERD](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=11305037&pageVersion=2) | v2; cùng Owner; 25/10/2026 01:15:41 UTC; Confluence LPKB | Candidate REVIEW_COMMENT có version/actor/sectionRef?/message/time; chưa định nghĩa type hoặc remap |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md), [Standards v3](../engineering/LivingDocs_Backend_Engineering_Standards_v3.md), [Gitflow](../gitflow.md), Flow 1 local | Repository/local theo chỉ định, nền 01608d1; rà lại 30/11 | JPA/service/mapper/DTO, success/problem, JWT/scope/RLS, Postman/Newman; Master được giữ nguyên |
| Người giao việc trong phiên | Xác nhận “ok triển khai theo hướng đề xuất và nhớ tạo report”, 29/11/2026 | Căn cứ chọn feedback-only, state gate, opaque optional sectionRef; không tự ghi thành Owner-published decision |
