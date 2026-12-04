# LIV-147 — API-117 Read Review Comments

Ngày cập nhật: **30/11/2026, UTC+7**.

Nhánh: `feature/LIV-147-s04-review-comments-read`; nền `e77b7a2`.

## Hành vi đã chọn và triển khai

Người dùng giao chọn phương án ít rủi ro và triển khai ngày 29/11/2026 sau khi rà
contract API-117/118, nội dung/template và các service liên quan. Phương án đọc giữ
nguyên dữ liệu đã lưu, không thay workflow hoặc thiết kế thêm anchor chưa có nguồn.
Đây là lựa chọn triển khai cho endpoint đọc; không sửa quyết định trên Confluence,
không tự coi các contract candidate của service khác là đã được phê duyệt.

`GET /api/v1/document-versions/{versionId}/review-comments?page=0&size=20`

Response: `SuccessResponse<ReviewCommentList>`, code `REVIEW_COMMENTS_LOADED`.
Data gồm versionId, items, page, size, totalElements.

| Field item | Ý nghĩa |
| --- | --- |
| id | UUID của comment đã lưu |
| versionId | DocumentVersion mà comment thuộc về |
| actorIdentityId | UUID người gửi đã lưu, không lấy từ query/header của người đọc |
| sectionRef | Chuỗi tham chiếu lịch sử nguyên văn; nullable |
| message | Nội dung phản hồi nguyên văn |
| createdAt | Thời điểm tạo đã lưu |

**Quy tắc section/anchor:** sectionRef là opaque historical reference. Nội dung đổi,
section bị đổi tên hoặc xóa không khiến GET tự remap, bỏ comment hay khẳng định
anchor vẫn trỏ đúng nội dung hiện tại. SectionRef null được giữ null. Response không
gán commentType/request-change hoặc anchor-validity khi DB chưa lưu dữ liệu đó.
Consumer không được hiểu sectionRef là bằng chứng anchor hiện tại còn hợp lệ.
Đây là cách xử lý anchor đã chọn, không phải thuật toán remap còn thiếu trong task.
API-117 chỉ đọc reference đã lưu; không chứng minh reference đó tương ứng với một
section thật hoặc giao diện có thể nhảy đến đúng đoạn. Xây giao diện và tự tìm vị
trí mới cho comment không thuộc phần triển khai endpoint đọc này.

Dữ liệu đọc từ bảng canonical review_comments. Sort tăng dần theo (createdAt, id),
kể cả timestamp trùng. Page bắt đầu 0; default size 20, max 100. Version có quyền đọc
nhưng không có comment trả 200/items rỗng. Page vượt cuối trả items rỗng cùng total.
Paging ổn định trên tập dữ liệu không đổi; không giữ snapshot xuyên nhiều request
khi có ghi mới đồng thời.

GET không ghi comment/audit, không đổi document state/revision/content, không
remap anchor. Bản ghi cũ, comments của nhiều lần review và sectionRef nguyên gốc
vẫn được trả theo version. Không enrich tên người dùng hoặc đọc schema S01/S02.

## Xác thực, scope và transaction

JWT → Gateway verify → S04 verify độc lập → shared S01 API-038 transport →
DocumentReadPolicy → tenant/workspace/repository check → JPA scoped query → mapper.

- DOCUMENT_READ + WORKSPACE_VIEW trong cùng workspace grant; repository-bound
  version phải có đúng repository trong grant đó. Không bắt buộc Staff role.
- Version không gắn repository vẫn cần đúng workspace; không thêm document ACL.
- Không nhận tenant/actor/role từ query làm authorization evidence. Resource ngoài
  quyền và resource không tồn tại cùng trả 404.
- Resolve S01 trước DB transaction. Không gọi fresh API-039, Service JWT hoặc S02
  cho GET; S01 lỗi/malformed thì fail closed, không fallback quyền cache.
- State/scope/page/count đọc trong cùng readOnly REPEATABLE_READ transaction;
  tenant và statement timeout transaction-local trên connection Hibernate.
- MapStruct strict, DTO class/private fields; không trả Entity hoặc internal grants.

| HTTP | Trường hợp |
| --- | --- |
| 200 | Scoped comments hoặc danh sách rỗng |
| 400 | UUID/query sai, query lạ/trùng/rỗng, page/size vượt cap hoặc offset vượt Integer.MAX_VALUE |
| 401 | JWT thiếu/sai hoặc S01 từ chối authentication |
| 403 | Thiếu quyền đọc |
| 404 | Version không tồn tại hoặc ngoài tenant/workspace/repository scope |
| 405 / 406 | Method không hỗ trợ / Accept không hỗ trợ |
| 500 | Persistence/query timeout, không lộ SQL/chi tiết nội bộ |
| 503 | Authority unavailable hoặc malformed |

Success có Cache-Control: no-store và X-Correlation-ID. Lỗi dùng RFC 9457
application/problem+json, stable code/correlationId. Correlation được propagate
sang API-038. POST API-118 giữ trạng thái candidate, không triển khai trong task này.

## Đối chiếu Master Decision và tài liệu

| Yêu cầu | Đối chiếu code và kiểm chứng |
| --- | --- |
| Service interface/implementation, JPA, strict MapStruct, DTO class | Controller gọi ReviewCommentsService; implementation sở hữu transaction; scoped Spring Data JPA query; không expose entity |
| SuccessResponse và RFC 9457 | Typed ReviewCommentList/ReviewCommentView, success code, no-store/correlation; HTTP tests và runtime/canonical schema parity |
| JWT và scope tại domain service | Gateway/S04 verify độc lập; API-038 subject/tenant/grants; DocumentReadPolicy kiểm permissions cùng workspace grant và repository |
| Tenant isolation/RLS | Tenant context transaction-local cùng Hibernate connection; test runtime role, foreign resource, pooled connection và GET không ghi |
| Postman/Newman và negative cases | Có collection/runner riêng, real Gateway/S01/S04 và PostgreSQL; không coi fixture comments là writer API proof |
| FR-REV-007 và logical REVIEW_COMMENT | Đọc version/sectionRef?/actor/message/time theo dữ liệu canonical; giữ reference lịch sử. Nguồn không bắt buộc thuật toán remap |

Master Decision dùng để đối chiếu và được giữ nguyên. Không phát hiện lệch baseline
trong phần GET đã rà; schema nguồn vẫn candidate, Owner acceptance/remote CI/FE
integration cần bằng chứng riêng trước khi coi toàn Story hoàn tất.

## Database và cấu hình

Không thêm migration hoặc cột anchor/classification. Tái sử dụng bảng review_comments,
tenant FK/RLS và index idx_review_comments_timeline của V1. Sort thêm id để xử lý
timestamp trùng. Flyway/RLS vẫn **7 migrations / 13 bảng**; không đổi CI counts.

JPA entity immutable và Spring Data JPA repository chỉ expose scoped read query.
Service interface/implementation giữ transaction; Controller không truy vấn DB.
Không thay đổi mutation/guard của Submit, Staff Decision hoặc API khác.

| Biến môi trường | Mặc định |
| --- | --- |
| S04_REVIEW_COMMENTS_DEFAULT_PAGE_SIZE | 20 |
| S04_REVIEW_COMMENTS_MAX_PAGE_SIZE | 100 |
| S04_REVIEW_COMMENTS_QUERY_TIMEOUT_MS | 2000 |

Các giá trị phải dương, default size không vượt max; timeout tính theo mỗi câu lệnh DB.
Compose và .env.example đồng bộ ba biến trên. Không sửa .env thật.
Gateway đã có GET route; không thêm public internal route.
Canonical OpenAPI/DTO/runtime Springdoc đồng bộ, inventory API-117 IN_PROGRESS.

## Kiểm chứng

| Kiểm chứng | Kết quả / bằng chứng |
| --- | --- |
| API-117 focused | **15 tests PASS**, 0 failure/error/skip, 29/11/2026 22:51:47 UTC+7; target/liv147-focused.log |
| Full S04 verify/JAR | **168 tests PASS**, 0 failure/error/skip; BUILD SUCCESS, tạo JAR của nhánh chỉ đọc; 30/11/2026 11:32:40 UTC+7; target/liv147-20261130-verify.log |
| OpenAPI và inventory | **6 specs PASS**; **114 APIs / 91 public method-path / 19 route groups PASS** ngày 30/11; POST API-118 còn candidate trên nhánh này |
| Gateway/S01/S04/PostgreSQL/Redis + Newman | **13 runner checks, 25 requests / 68 assertions PASS**, 0 failed/skipped assertions; 30/11/2026 11:32:56–11:34:26 UTC+7; target/api117-20261130-integration.json và target/liv147-20261130-integration.log |

15 tests riêng gồm API/DB/contract (13), mapper (1) và actual application restart (1).
Bao phủ: empty list; actor/time/text/nullable section chính xác; nhiều page khi trùng
timestamp; không lẫn version; scope/permissions/non-Staff; malformed JWT/authority;
RLS qua runtime role và pooled connection; timeout rồi recovery; unsupported PUT/media;
runtime/canonical parity; anchor không bị remap sau content edit; không ghi dữ liệu.

Tests component dùng PostgreSQL/RLS thật, signing authority/API-038 là test-only.
Không dùng test adapter hoặc SQL fixture để gọi API-118 create/readback đã hoàn thành.

Live runner dùng JWT phát hành từ S01 thật, API-038 và resource grants thật trong
DB tạm; Gateway và S04 là các process từ JAR đã build. Có 24 requests Newman qua
Gateway và một PUT trực tiếp S04 để kiểm 405; Gateway chỉ route method allowlist.
Runner còn kiểm thiếu JWT ở Gateway và JWT sai ở S04, không phụ thuộc fresh workload
secret cho GET, migration/RLS 7/13 và số bản ghi không tăng sau các lượt đọc.

| Phase Newman | Request / assertion | Hành vi đã kiểm |
| --- | --- | --- |
| Canonical comments | 19 / 50 | Actor/time/message/section null hoặc có giá trị; timestamp tie/paging/empty; foreign tenant/workspace/repository/version; bad query/UUID/media; unsupported PUT tại S04 |
| Content changed | 1 / 4 | Sau khi thêm content revision và tăng version revision bằng fixture, comment/sectionRef giữ nguyên |
| Restart persisted | 1 / 4 | Restart process/pool S04 thật, dữ liệu trước–sau bằng nhau |
| Non-Staff reader | 1 / 4 | Xóa Staff role nhưng Developer còn quyền đọc thì GET vẫn 200 |
| Repository revoked | 1 / 2 | Thu hồi repository grant → 404 |
| Permission removed | 1 / 2 | Xóa quyền đọc → 403 |
| S01 unavailable | 1 / 2 | Dừng S01 → 503, không fallback quyền cũ |

Comments/content/grants được tạo bằng SQL fixtures có ghi nhãn. Các service/DB
thật được dùng để kiểm đường đọc, không chứng minh writer API-118, FE hoặc AI.
Container riêng của lượt chạy đã cleanup và kiểm lại. JSON evidence ghi hash của
7 artifacts (3 JARs, 3 runner/helper scripts, collection), đã đối chiếu khớp file local.

| Artifact đã chạy | SHA-256 |
| --- | --- |
| S04 JAR | ffc5192ffd6339003236b88ee29261d1be978b29304dd7257b3dbad92c4f0f5c |
| Collection LIV-147 | 94121287a993904f2eee094fbc6779aebe2c7d2ef2db332598f794ac67019bd2 |

Hai lượt full verify đầu có 36 failures/1 error ở mutation authorization, giữ tại
target/liv147-verify.log và target/liv147-verify-isolated.log. Tắt config import
không giải quyết được lỗi. Chẩn đoán xác nhận client dùng chung không trỏ về test
authority vì harness chỉ cấu hình namespace cũ. PostgresTestSupport đã pin thêm
namespace livingdocs.authorization vào fixture cho mọi component/restart test.
Sau sửa, full verify 168 tests PASS; phép chẩn đoán tạm đã được thu hồi.
Không đổi runtime guard/timeout; không đưa cấu hình authority giả vào production.

Lượt Newman đầu kỳ vọng 405 cho PUT qua Gateway, trong khi method này không được
route. Test đã chuyển đúng về S04 trực tiếp và toàn collection chạy lại PASS;
evidence lượt đầu giữ tại target/api117-s01-integration.json.attempt1 và log .attempt1.
Logs, JSON, JAR và Surefire dưới target/ bị ignore; không commit artifacts hoặc secret.

Chạy từ backend/document-governance-service:

```powershell
mvn -B -ntp verify
```

Chạy integration từ repository root sau khi có JARs S01/S04/Gateway:

```powershell
python -X utf8 scripts/test_api117_s01_integration.py --newman-cli "$env:TEMP/livingdocs-newman/node_modules/newman/bin/newman.js"
```

[Collection Postman](../../tests/postman/liv147-review-comments.postman_collection.json),
[runner integration](../../scripts/test_api117_s01_integration.py),
[API/DB/contract tests](../../backend/document-governance-service/src/test/java/com/livingdocs/document/ReviewCommentsApiIntegrationTest.java),
[restart test](../../backend/document-governance-service/src/test/java/com/livingdocs/document/ReviewCommentsRestartIntegrationTest.java).

## Đối chiếu Acceptance Criteria và giới hạn

| Yêu cầu LIV-147 | Triển khai / giới hạn |
| --- | --- |
| Đọc comments theo version/section/actor/time | Đã có typed endpoint; dữ liệu giữ nguyên từ canonical S04 table |
| Comment tạo qua API-118 đọc lại qua API-117 | Dependency của nhánh writer. Cặp tạo→đọc→restart đã được kiểm chứng trên working snapshot API-118 ngày 29/11 (37 requests/154 assertions); nhánh này chỉ chứa GET và tái kiểm độc lập với SQL comment fixtures. POST được giữ riêng theo Flow 1 |
| Anchor cũ khi content đổi | Giữ reference lịch sử nguyên văn; có test khi content đổi. Không tự remap hoặc chứng nhận anchor hiện tại. Đây là hành vi đã chọn, không phải thiếu thuật toán bắt buộc |
| Phân loại comment/request-change | Không suy từ message hoặc mặc định loại; DB chưa lưu. Writer/API-118 và FE cần phối hợp nếu thêm phân loại |
| Paging, empty list, không nhầm version | Test thực thi trên DB; deterministic createdAt/id; không bảo đảm snapshot xuyên nhiều request có writer đồng thời |
| Restart, wrong scope/permission, GET không mutate | Component tests và lượt Gateway/S01/S04/PostgreSQL thật PASS như bảng evidence; không thay kiểm chứng deploy/HA |
| Gateway/FE/Owner acceptance, CI/review DoD | Gateway/backend có evidence riêng. Tích hợp FE là bằng chứng phối hợp còn thiếu, không đồng nghĩa task backend phải xây UI. Remote CI/review và nghiệm thu toàn Story chưa có bằng chứng |
| AI/authoring/S02 | Không phải dependency để GET đọc comments hiện có; không triển khai hoặc tuyên bố đã kiểm chứng các writer/pipeline đó |

## Nguồn đối chiếu

Confluence dùng đúng phiên bản do **TIỀN HUỲNH PHẠM HỮU** publish, kiểm lại version author
catalog/SRS/logical ERD ngày 30/11/2026; không dùng các bản mới hơn do người khác publish.
Candidate giữ trạng thái candidate. User giao lựa chọn phương án
read ít rủi ro trong phiên là căn cứ triển khai giới hạn ở trên, không mở quyền sửa
contract của service khác.

| Nguồn | Phiên bản / tác giả / thời gian | Nội dung áp dụng |
| --- | --- | --- |
| [LIV-147](https://huutiense25.atlassian.net/browse/LIV-147) | Jira; reporter HAI NGUYEN XUAN; updated 23/11/2026 14:49:39 UTC+7; đọc lại 30/11 | Scope/AC đọc comments; In Progress, 0 comments. Reporter không xác định tác giả mọi sửa description |
| [LIV-148](https://huutiense25.atlassian.net/browse/LIV-148) | Jira, description đọc lại 30/11 | Writer tách riêng. Người giao việc đã chọn feedback-only trong phiên 29/11; không tự coi là Owner-published contract |
| [LIV-133](https://huutiense25.atlassian.net/browse/LIV-133) | Jira Done; comment 10125 của TIỀN HUỲNH PHẠM HỮU, 06/11/2026 | Alignment có phân biệt candidate; không phải duyệt mọi DTO |
| [LD-API-001](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=11337744&pageVersion=2) | v2/catalog v0.4; TIỀN HUỲNH PHẠM HỮU, 24/10/2026 14:57:37 UTC | GET API-117, ReviewCommentList, DOCUMENT_SCOPE |
| [SRS](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3702801&pageVersion=3) / [URS](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3702793&pageVersion=3) | Cùng Owner, v3; 19/10/2026 19:10:36 / 18:49:10 UTC | FR/UR-REV-007 feedback theo section, không wire schema |
| [Data Analysis](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=11305029&pageVersion=2) / [Logical ERD](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=11305037&pageVersion=2) | Cùng Owner, v2; 25/10/2026 01:14:54 / 01:15:41 UTC | Candidate REVIEW_COMMENT: version, actor, sectionRef nullable, message, time |
| [OpenAPI README](../../contracts/openapi/README.md), [S04](../../contracts/openapi/s04-document.yaml), [S03](../../contracts/openapi/s03-intelligence.yaml), [S05](../../contracts/openapi/s05-ai.yaml) | Repo e77b7a2 và develop 9b97816, đọc 29/11 | Các API liên quan còn candidate; không có anchor contract để tự kế thừa |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md), [Standards v3](../engineering/LivingDocs_Backend_Engineering_Standards_v3.md), [Gitflow](../gitflow.md), Flow 1 local | Bản repo/local theo chỉ định | Layer/JPA/mapper/envelope/RLS/error và phạm vi task; Master giữ nguyên |
