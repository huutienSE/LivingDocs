# LIV-146 — API-121 Review History

Ngày cập nhật: **29/11/2026, UTC+7**.

Nhánh: `feature/LIV-146-s04-review-history`.

## Đối chiếu task LIV-146

[Jira LIV-146](https://huutiense25.atlassian.net/browse/LIV-146) được đọc lại ngày
29/11/2026; trạng thái **In Progress**, cập nhật gần nhất 27/11/2026 07:01:51 UTC+7.
Backend API-121 đã triển khai và có kiểm chứng local. Task chưa đủ điều kiện đóng
vì còn nghiệm thu DTO/FE, bằng chứng PASS qua S02 thật và CI/review theo DoD.

| Yêu cầu / Acceptance Criteria | Đã triển khai và bằng chứng | Giới hạn / phần còn chờ |
| --- | --- | --- |
| GET review-history chạy thật, controller–service–persistence | Controller gọi Service interface/implementation; JPA đọc view V7 trên PostgreSQL; trả typed success response | Triển khai trên nhánh task; chưa deploy |
| Đọc ReviewDecision/DocumentAudit và history liên quan do S04 sở hữu | View hợp DocumentAudit, ReviewDecision chưa có audit liên kết và ContentRevision; nối note Submit theo submission ID; không cross-service SQL | Phạm vi nguồn đọc cụ thể ở phần Hành vi API; không bao gồm mọi bảng lịch sử của S04 |
| Actor, thời gian, action/decision, feedback, state/stage và status hiện tại | DTO có actorRef/occurredAt/action/decision/feedback/note/round, state/stage/revision trước–sau khi đã lưu; header trả state/stage/revision hiện tại; mapper và runtime schema tests PASS | Không đoán trường legacy thiếu; actorRef chưa được làm giàu tên hiển thị/loại AI–human; shape còn chờ Owner/FE nghiệm thu |
| Trace Submit/PASS/Return/resubmit và chỉnh sửa liên quan | Component test thực thi đủ Submit → Return → resubmit → PASS trên S04/PostgreSQL; live runner thực thi Submit → Return → resubmit, giữ lịch sử các vòng trước | Component dùng JWT/authority/source adapter dành cho test; successful protected PASS với S02 thật chưa có. Content revisions trong runner được tạo bằng SQL, chưa chứng minh edit qua API/AI thật |
| Paging/thứ tự ổn định, không trùng/mất trên tập dữ liệu không đổi | Sort occurredAt/id; test timestamp trùng, ID trùng giữa các nguồn, nhiều page và page vượt cuối PASS | Offset paging không giữ snapshot xuyên nhiều request khi có ghi mới đồng thời |
| Chưa có history trả rỗng hợp lệ; dữ liệu giữ nguyên sau restart | Empty-history test PASS; restart application/pool trong component và restart process S04 trong live runner PASS, dữ liệu trước–sau bằng nhau | Kiểm chứng local; không thay kiểm chứng deploy/HA |
| DOCUMENT_SCOPE, wrong tenant/scope/permission bị từ chối | JWT Gateway/S04, API-038, quyền đọc cùng grant, exact workspace/repository và RLS; tests 401/403/404/503, revoke và tái dùng connection PASS | Không bắt buộc Staff role theo DOCUMENT_SCOPE; không thêm ACL document riêng hoặc gọi fresh API-039 cho GET |
| GET không ghi lại/xóa history hoặc mutate state | Read-only repeatable-read transaction; runner so revision và số audit/decision/submit/content rows trước–sau GET PASS | Không tạo bổ sung lịch sử đã thiếu từ writer cũ |
| Unit, API/contract, PostgreSQL integration và negative tests | 17 tests riêng cho history; toàn bộ S04 regression 153 tests PASS ngày 29/11 | Component tests không thay toàn bộ integration liên service thật |
| Postman/Newman qua API/Gateway thật | Collection/runner riêng; 26 requests, 86 assertions và 13 runner checks PASS ngày 28/11 với S01 JWT/API-038/039, Gateway, S04, PostgreSQL/Redis thật | Grants/content là fixtures; không FE/AI/authoring; không chạy lại Newman ngày 29/11 |
| OpenAPI + Swagger đồng bộ và Gateway/FE integration | Canonical OpenAPI/DTO/runtime Springdoc được so bằng test; 6 specs và route inventory PASS; Gateway route đã chạy thật | Owner/FE chưa nghiệm thu payload hoặc chạy flow FE; inventory giữ IN_PROGRESS |
| CI/review đạt DoD; báo rõ dependency | CI expected migrations/RLS đã đồng bộ 7/13; dependency và kết quả local được ghi trong report | Chưa có remote CI/review cho thay đổi API-121; local PASS không đủ đóng sub-task hoặc parent Story |

## Hành vi API

`GET /api/v1/document-versions/{versionId}/review-history?page=0&size=20`

Trả `SuccessResponse<ReviewHistoryView>` với code `REVIEW_HISTORY_LOADED`:

- `versionId`, `documentId`, `state`, `reviewStage` và `revision` hiện tại.
- `items`: người thực hiện, thời gian, action/decision, feedback/note, vòng review,
  trạng thái và revision trước–sau nếu có dữ liệu đã lưu.
- `page`, `size`, `totalElements`. Version chưa có lịch sử trả 200 với items rỗng.

Dữ liệu đọc từ DocumentAudit, ReviewDecision và ContentRevision của version trong
S04. Decision đã có audit liên kết chỉ xuất hiện một lần; decision cũ chưa có audit
vẫn trả phần dữ liệu đã lưu. Content revision có `contentRevisionNo`, khác revision
dùng kiểm soát cập nhật DocumentVersion. Trường chưa biết giữ null; không đoán liên
kết giữa content revision và edit audit, hoặc phân loại AI/người dùng khi thiếu dữ liệu.

Submit được đọc qua DocumentAudit có submission ID liên kết với SubmitRequest;
view không tạo event riêng cho một SubmitRequest thiếu audit. View hiện không đọc
độc lập ApprovalDecision, ReviewComment hoặc RevalidationRecord. Các audit cùng
version vẫn được đọc; API này không chứng nhận mọi loại lịch sử S04 đã được thu thập
đầy đủ hoặc các writer tương ứng đã hoàn thành.

Item có ID kèm nguồn: `AUDIT:<UUID>`, `REVIEW_DECISION:<UUID>`, `CONTENT_REVISION:<UUID>`.
Thứ tự tăng dần theo `(occurredAt, id)` giúp phân trang không trùng/mất bản ghi trên
tập dữ liệu không đổi, kể cả timestamp bằng nhau. Không bảo đảm cùng tập kết quả
giữa nhiều request nếu có ghi mới đồng thời.

GET không đổi state/revision hoặc thêm/xóa audit, decision, submit, content revision.
Response có `Cache-Control: no-store`, `X-Correlation-ID`; không trả raw audit
metadata, authorization snapshot hoặc source-validation payload.

## Xác thực và quyền đọc

JWT → Gateway xác thực → S04 xác thực độc lập → S01 API-038 → kiểm quyền đọc và
tenant/workspace/repository → đọc history trong S04.

Cần DOCUMENT_READ + WORKSPACE_VIEW trong cùng workspace grant. Version gắn repository
cần đúng repository grant; version không gắn repository vẫn cần đúng workspace.
Không bắt buộc role Staff, không tạo ACL document riêng hoặc tin role/tenant header
do client gửi. Quyền hiện tại của document/version quyết định quyền đọc history.

GET không gọi fresh API-039 hoặc S02. S01 lỗi/context không hợp lệ không được thay
bằng quyền cache. Correlation ID hợp lệ được chuyển sang API-038. State, page và
count đọc trong cùng transaction readOnly, REPEATABLE_READ; tenant và statement
timeout đặt transaction-local trên cùng connection JPA.

| HTTP | Trường hợp |
| --- | --- |
| 200 | Đọc thành công, bao gồm lịch sử rỗng |
| 400 | UUID/query sai; tham số lạ/trùng/rỗng; page/size vượt giới hạn |
| 401 | JWT thiếu hoặc không hợp lệ |
| 403 | Thiếu quyền đọc |
| 404 | Version không tồn tại hoặc ngoài tenant/workspace/repository được cấp quyền |
| 405 / 406 | Method hoặc response media type không được hỗ trợ |
| 500 | Lỗi đọc DB/query timeout; không lộ SQL/chi tiết nội bộ |
| 503 | S01 không khả dụng hoặc access context không hợp lệ |

Lỗi dùng RFC 9457 application/problem+json, có code và correlationId.

## Database và cấu hình

V7 tạo view `document.review_history` với `security_invoker=true` và ba timeline
indexes. Runtime role đọc view vẫn chịu RLS của base tables; query giới hạn tenant
và version. Không đọc/join schema của service khác. Flyway có **7 migrations**, vẫn
có **13 bảng RLS**; view không tạo bảng dữ liệu mới. V1–V6 giữ nguyên.

| Biến môi trường | Mặc định | Tác dụng |
| --- | --- | --- |
| S04_REVIEW_HISTORY_DEFAULT_PAGE_SIZE | 20 | Số item khi không truyền size |
| S04_REVIEW_HISTORY_MAX_PAGE_SIZE | 100 | Giới hạn size |
| S04_REVIEW_HISTORY_QUERY_TIMEOUT_MS | 2000 | Thời gian tối đa mỗi câu lệnh DB, ms |

Compose chuyển tiếp ba biến trên. Page bắt đầu từ 0; offset không vượt
Integer.MAX_VALUE. Cấu hình phải dương và default page size không vượt max.
Gateway đã có route GET này.

## Kiểm chứng

| Kiểm chứng | Kết quả đã chạy | Thời điểm / bằng chứng |
| --- | --- | --- |
| Regression S04 hiện tại, `mvn -B -ntp test` | **153 tests PASS**, 0 failure/error/skip; BUILD SUCCESS | 29/11/2026 22:20:41 UTC+7; target/liv146-audit-20261129-tests.log, Surefire XML |
| Build/JAR S04, `mvn -B -ntp verify` | **153 tests PASS**, BUILD SUCCESS, tạo JAR dùng cho live runner | 28/11/2026 00:45:27 UTC+7; target/liv146-verified-final.log |
| Gateway/S01/S04/PostgreSQL/Redis và Newman | **13 checks, 26 requests, 86 assertions PASS**, không failed/skipped assertions | 28/11/2026 00:46:34–00:49:59 UTC+7; target/api121-s01-integration.json, target/liv146-s01-integration.log |
| OpenAPI | **6 specs PASS**; có test so sánh schema runtime/canonical API-121 | openapi-spec-validator; kiểm lại ngày 29/11 |
| Gateway inventory | **114 APIs, 91 public method/path, 19 route groups PASS** | scripts/validate_gateway_openapi.py; kiểm tra tĩnh ngày 29/11 |

17 tests riêng gồm ReviewHistoryApiIntegrationTest (13), ReviewHistoryMapperTest (2),
DocumentReadPolicyTest (1) và ReviewHistoryRestartIntegrationTest (1). Bằng chứng:
[API/DB/contract tests](../../backend/document-governance-service/src/test/java/com/livingdocs/document/ReviewHistoryApiIntegrationTest.java),
[mapper tests](../../backend/document-governance-service/src/test/java/com/livingdocs/document/ReviewHistoryMapperTest.java),
[policy test](../../backend/document-governance-service/src/test/java/com/livingdocs/document/DocumentReadPolicyTest.java),
[restart test](../../backend/document-governance-service/src/test/java/com/livingdocs/document/ReviewHistoryRestartIntegrationTest.java).

Test bao phủ history rỗng; Submit/Return/resubmit; actor/feedback/review round;
decision không lặp; timestamp bằng nhau; phân trang; tenant/workspace/repository;
non-Staff có quyền đọc; JWT/context sai; timeout; method/media; RLS khi tái dùng
connection và dữ liệu còn nguyên sau restart S04 thật.

Sau Return/resubmit thật: version revision 3, một decision, ba audits, history gồm
5 records. Thu hồi repository trả 404, xóa quyền đọc trả 403, dừng S01 trả 503.
GET không tăng revision hoặc số bản ghi. Grants/content dùng SQL fixtures trên DB
tạm; không thay bằng chứng onboarding hoặc chỉnh sửa nội dung qua API. Container
của lượt chạy đã được dọn sau test.

PASS thành công có trong component test dùng source adapter dành cho test. Với
Gateway/S01 thật và chưa có adapter S02, protected PASS trả
`503 SOURCE_VALIDATION_UNAVAILABLE`, không đổi revision hoặc thêm history.

Ngày 29/11 đã chạy lại Maven test; chưa chạy lại Maven verify/JAR hoặc Newman.
SHA-256 của 7 artifacts trong JSON integration vẫn khớp file local khi kiểm lại;
không dùng kết quả ngày 28/11 để ghi là một lượt integration mới. Lượt cập nhật
report này chỉ đối chiếu lại evidence, không chạy thêm test.
Logs/JSON/Surefire nằm trong backend/document-governance-service/target/.

Chạy regression từ backend/document-governance-service:

```powershell
mvn -B -ntp verify
```

Chạy integration từ repository root sau khi build JARs S01/S04/Gateway:

```powershell
python -X utf8 scripts/test_api121_s01_integration.py --newman-cli "$env:TEMP/livingdocs-newman/node_modules/newman/bin/newman.js"
```

[Collection Postman](../../tests/postman/liv146-review-history.postman_collection.json)
và [runner integration](../../scripts/test_api121_s01_integration.py).

## Giới hạn còn lại

| Phần | Trạng thái |
| --- | --- |
| S02 — dependency của mutation PASS | Chưa tích hợp successful protected PASS qua trusted S02 validator; live runner kiểm 503/fail closed. Đây là phần AC chuỗi workflow chưa được chứng minh bằng dịch vụ thật, không phải dependency để GET history hoạt động |
| Nội dung chỉnh sửa | Đã đọc ContentRevision/editor/time đã lưu; chưa có bằng chứng trace edit qua API/AI thật. Không triển khai writer AI/authoring/minor edit trong endpoint đọc này |
| Nguồn lịch sử | Chỉ hợp ba nguồn nêu trên; Submit cần audit liên kết; chưa đọc độc lập ApprovalDecision/ReviewComment/RevalidationRecord hoặc chứng minh audit capture đầy đủ toàn hệ thống |
| Dữ liệu cũ | Trường chưa lưu giữ null; không backfill hoặc đoán quan hệ |
| Contract/FE | DTO đã cụ thể và đồng bộ OpenAPI/runtime; chưa có Owner/FE acceptance hoặc FE flow evidence, inventory giữ IN_PROGRESS |
| Phạm vi event | Jira yêu cầu trace review và chỉnh sửa liên quan; taxonomy field-level để giới hạn thêm các loại audit của version chưa được Owner chốt |
| CI/review/deploy | Chưa deploy API-121; chưa có bằng chứng remote CI/review đáp ứng DoD cho thay đổi này, chưa đủ điều kiện đóng LIV-146. Parent Story/Flow 1 cần nghiệm thu end-to-end riêng |

## Nguồn đối chiếu

Confluence chỉ dùng **phiên bản do TIỀN HUỲNH PHẠM HỮU publish**, đã kiểm tra
version author và lịch sử phiên bản ngày 29/11/2026. Publish không tự đồng nghĩa
contract đã nghiệm thu; giữ đúng trạng thái của từng tài liệu.

| Nguồn | Phiên bản / người publish / thời gian UTC | Nội dung áp dụng |
| --- | --- | --- |
| [Jira LIV-146](https://huutiense25.atlassian.net/browse/LIV-146) | Reporter/assignee HAI NGUYEN XUAN; updated 27/11/2026 07:01:51 UTC+7; đọc lại 29/11; In Progress, 0 comments | Scope và từng AC được đối chiếu ở bảng đầu; trạng thái Jira không phải bằng chứng runtime |
| [LD-API-001](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=11337744&pageVersion=2) | v2/catalog v0.4; TIỀN HUỲNH PHẠM HỮU, 24/10/2026 14:57:37 UTC | API-121, ReviewHistoryView, DOCUMENT_SCOPE; catalog còn candidate |
| [REQ-07 SRS](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3702801&pageVersion=3) | v3; TIỀN HUỲNH PHẠM HỮU, 19/10/2026 19:10:36 UTC | FR-REV-004 trace AI/human edits và previous review actions; FR-REV-011 latest normalized status; bản candidate. Không dùng v4 do người khác publish |
| [LD-ARCH-003](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=10190849&pageVersion=1) | v1; TIỀN HUỲNH PHẠM HỮU, 22/10/2026 18:11:27 UTC | S04 sở hữu document/review/history; không cross-service SQL; không dùng v2 do người khác publish |
| [LD-ARCH-005](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=10715150&pageVersion=1) | v1; TIỀN HUỲNH PHẠM HỮU, 23/10/2026 15:15:02 UTC | Logical isolation/resource scope; physical isolation design vẫn G2 candidate |
| [GOV-04 Decision Log](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3112962&pageVersion=9) | v9; TIỀN HUỲNH PHẠM HỮU, 18/10/2026 10:02:28 UTC | Document kế thừa repository access; bảo toàn history/audit; quản lý thay đổi phạm vi |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md), [Standards v3](../engineering/LivingDocs_Backend_Engineering_Standards_v3.md) | Bản repo theo chỉ định; 13/11/2026 | Layer/service interface, JPA/Flyway/RLS, DTO/mapper, success envelope, RFC 9457; Master giữ nguyên |
| [Gitflow](../gitflow.md), Flow 1 local | Bản repo/local, đọc 28/11 | Task branch, API mapping, quy trình kiểm chứng |
