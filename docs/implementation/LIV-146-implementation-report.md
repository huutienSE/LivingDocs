# LIV-146 — API-121 Review History

Người rà soát và tổng hợp: **Codex**.
Ngày kiểm chứng: **01/12/2026, Asia/Bangkok (UTC+7)**.

Nhánh: `feature/LIV-146-s04-review-history`.
Đã đồng bộ `origin/develop` tại `2efd43eeaa35282a57d779f7f5557a8b6129f0fb`
bằng merge `d57849312809c55e5f10f8b6f3b17bab828cb873`.

## Đối chiếu task LIV-146

[Jira LIV-146](https://huutiense25.atlassian.net/browse/LIV-146) được đọc lại ngày
01/12/2026; trạng thái **In Progress**, cập nhật gần nhất 27/11/2026 07:01:51 UTC+7.
Backend API-121 đã triển khai và có kiểm chứng local. Task chưa đủ điều kiện đóng
vì còn binding S01 → S02 thật, nghiệm thu DTO/FE, chuỗi mutation/history toàn tuyến và CI/review theo DoD.

| Yêu cầu / Acceptance Criteria | Đã triển khai và bằng chứng | Giới hạn / phần còn chờ |
| --- | --- | --- |
| GET review-history chạy thật, controller–service–persistence | Controller gọi Service interface/implementation; JPA đọc view V7 trên PostgreSQL; trả typed success response | Triển khai trên nhánh task; chưa deploy |
| Đọc ReviewDecision/DocumentAudit và history liên quan do S04 sở hữu | View hợp DocumentAudit, ReviewDecision chưa có audit liên kết và ContentRevision; nối note Submit theo submission ID; không cross-service SQL | Phạm vi nguồn đọc cụ thể ở phần Hành vi API; không bao gồm mọi bảng lịch sử của S04 |
| Actor, thời gian, action/decision, feedback, state/stage và status hiện tại | DTO có actorRef/occurredAt/action/decision/feedback/note/round, state/stage/revision trước–sau khi đã lưu; header trả state/stage/revision hiện tại; mapper và runtime schema tests PASS | Không đoán trường legacy thiếu; actorRef chưa được làm giàu tên hiển thị/loại AI–human; shape còn chờ Owner/FE nghiệm thu |
| Trace Submit/PASS/Return/resubmit và chỉnh sửa liên quan | Component test thực thi đủ Submit → Return → resubmit → PASS trên S04/PostgreSQL; runner lịch sử thực thi Submit → Return → resubmit, giữ lịch sử các vòng trước | Component dùng JWT/authority/source adapter dành cho test; successful protected PASS với S02 thật chưa có. Content revisions trong runner được tạo bằng SQL, chưa chứng minh edit qua API/AI thật |
| Paging/thứ tự ổn định, không trùng/mất trên tập dữ liệu không đổi | Sort occurredAt/id; test timestamp trùng, ID trùng giữa các nguồn, nhiều page và page vượt cuối PASS | Offset paging không giữ snapshot xuyên nhiều request khi có ghi mới đồng thời |
| Chưa có history trả rỗng hợp lệ; dữ liệu giữ nguyên sau restart | Empty-history test PASS; restart application/pool trong component và restart process S04 trong runner lịch sử PASS, dữ liệu trước–sau bằng nhau | Kiểm chứng local; không thay kiểm chứng deploy/HA |
| DOCUMENT_SCOPE, wrong tenant/scope/permission bị từ chối | JWT Gateway/S04, API-038, quyền đọc cùng grant, exact workspace/repository và RLS; tests 401/403/404/503, revoke và tái dùng connection PASS | Không bắt buộc Staff role theo DOCUMENT_SCOPE; không thêm ACL document riêng hoặc gọi fresh API-039 cho GET |
| GET không ghi lại/xóa history hoặc mutate state | Read-only repeatable-read transaction; runner so revision và số audit/decision/submit/content rows trước–sau GET PASS | Không tạo bổ sung lịch sử đã thiếu từ writer cũ |
| Unit, API/contract, PostgreSQL integration và negative tests | 17 tests riêng cho history; toàn bộ S04 regression 153 tests PASS ngày 01/12 | Component tests không thay toàn bộ integration liên service thật |
| Postman/Newman qua API/Gateway thật | Collection/runner riêng; evidence lịch sử 28/11 ghi 26 requests, 86 assertions và 13 checks trên baseline Gateway/S01/S04 lúc đó | Grants/content là fixtures; chưa chạy lại Newman với S01 hiện tại do thiếu S02 binding thật; không FE/AI/authoring |
| OpenAPI + Swagger đồng bộ và Gateway/FE integration | Canonical OpenAPI/DTO/runtime Springdoc được so bằng test; 6 specs và route inventory PASS; Gateway route có evidence lịch sử; không dùng kết quả cũ xác nhận baseline mới | Owner/FE chưa nghiệm thu payload hoặc chạy flow FE; inventory giữ IN_PROGRESS |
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

GET không gọi fresh API-039, Service JWT issuance hoặc trực tiếp S02 source validation.
S01 lỗi/context không hợp lệ không được thay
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

S01 trên develop hiện chỉ đưa repository grant vào API-038 khi binding S02 ACTIVE,
đúng tenant/workspace/repository và đúng verified binding revision.
Nếu workspace không còn repository grant hiệu lực, S01 loại DOCUMENT_*;
API-038 có thể vẫn trả 200 nhưng không còn DOCUMENT_READ. Khi không còn grant đọc đủ
quyền, history trả 403; nếu vẫn có grant đọc khác nhưng version ngoài scope, trả 404.
S04 không tự bổ sung quyền hoặc bỏ scope check khi binding chưa xác minh được.

Repository-free version được policy S04 đọc theo workspace. Tuy nhiên, S01 hiện
loại DOCUMENT_READ khi workspace không có repository grant hiệu lực; coverage này
cần S01/Owner chốt và kiểm chứng thật. Không áp fresh authorization của mutation
thành điều kiện bắt buộc cho GET history.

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

Trong đợt đồng bộ, PostgresTestSupport pin shared read/fresh transport
`livingdocs.authorization.*` vào authority test server hiện có, tránh cấu hình
môi trường phát triển ảnh hưởng component tests. Không thay production authorization,
không bổ sung S02 fixture để tuyên bố integration live PASS.


## Kiểm chứng ngày 01/12/2026

| Kiểm tra | Kết quả local | Bằng chứng / ranh giới |
| --- | --- | --- |
| S04 `mvn -B -ntp verify` | **PASS 153 tests, 0 failure/error/skip**; JAR build thành công 14:16:12 UTC+7 | `target/liv146-s01-v9-verify.log` |
| History suites | **17 tests**, nằm trong 153: API integration 13, mapper 2, DocumentReadPolicy 1, restart 1 | Surefire và log của lượt verify hiện tại |
| Canonical OpenAPI | **PASS 6 YAML specifications** | openapi-spec-validator; kiểm schema tĩnh |
| Gateway routes | **PASS 122 catalogued APIs, 99 exact method/path, 23 groups; no internal exposure** | `scripts/validate_gateway_openapi.py`; kiểm tĩnh |
| Compose | **PASS** ba history overrides và shared read URI/explicit false tới S04 | Render JSON cấu hình với giá trị khác default, không in secrets hoặc deploy service |
| Gateway → S01 hiện tại → S02 thật → S04 | **BLOCKED** | Chưa có endpoint/credential reference/repository connection S02 thật được xác minh cho môi trường chạy này |
| FE / remote CI / Owner acceptance | **NOT RUN / chưa nghiệm thu trong đợt này** | Local component PASS không thay các gate này |

Component tests dùng PostgreSQL/RLS thật, JWT ký bằng test key và authority/source
test adapters có ghi nhãn. Test bao phủ history rỗng; Submit/Return/resubmit/PASS;
actor/feedback/review round; decision không lặp; timestamp bằng nhau; nhiều page;
wrong tenant/workspace/repository, non-Staff có quyền đọc, JWT/context sai;
timeout/recovery, method/media, RLS pool reuse và history giữ nguyên sau restart.
Component PASS không chứng minh quyền S01/S02 hoặc mutation/source validation thật.

Collection: [liv146-review-history.postman_collection.json](../../tests/postman/liv146-review-history.postman_collection.json).
Runner: [test_api121_s01_integration.py](../../scripts/test_api121_s01_integration.py).
Runner dùng harness queue có SQL setup grant OPERATOR_ATTESTED, chưa đáp ứng
verified binding lifecycle S01 hiện tại. Không chạy lại để tuyên bố tích hợp thật
khi chưa có S02. Cần grant qua lifecycle hợp lệ rồi chạy lại collection trên môi trường thật.

### Bằng chứng lịch sử

Lượt 28/11/2026 ghi **13 checks, 26 requests, 86 assertions PASS**
trên Gateway/S01/S04/PostgreSQL/Redis baseline lúc đó:
`target/api121-s01-integration.json`, `target/liv146-s01-integration.log`.
Grants/content/legacy audits có SQL fixtures; không chứng minh production onboarding,
authoring hoặc AI. Các kết quả này không phải integration PASS của baseline S01 hiện tại.

Runner lịch sử đã kiểm Return/resubmit, restart S04 process, revoke repository/read permission,
S01 unavailable và GET không làm đổi revision/số bản ghi.
Protected PASS khi thiếu source adapter trả `503 SOURCE_VALIDATION_UNAVAILABLE`
và không thêm history; successful PASS chỉ có component evidence bằng test adapter.
Không dùng fail-closed hoặc fixture để tuyên bố successful PASS với S02 thật.

Regression hiện tại chạy từ `backend/document-governance-service`:

```powershell
mvn -B -ntp verify
```

Logs/JSON/Surefire trong `backend/document-governance-service/target/` là evidence local;
không cộng các XML cũ còn lại từ nhánh khác thành số tests của lượt hiện tại.

## Giới hạn còn lại

| Phần | Trạng thái |
| --- | --- |
| S01 → S02 binding thật | API-038 hiện phụ thuộc binding verification cho repository grants. Cần endpoint, service authentication/credential reference, repository connection thật và grant ACTIVE/VERIFIED đúng revision; kiểm revoke/inactive/unavailable. Chưa đủ evidence auth toàn tuyến trên baseline mới |
| Quyền repository-free | S04 đã có workspace policy; DOCUMENT_READ upstream cho workspace không có repository hiệu lực cần S01/Owner chốt, không tự cấp quyền bù |
| S02 — dependency của mutation PASS | Chưa tích hợp successful protected PASS qua trusted S02 validator; runner lịch sử kiểm 503/fail closed. Đây là phần AC chuỗi workflow chưa được chứng minh bằng dịch vụ thật, không phải dependency để GET history hoạt động |
| Nội dung chỉnh sửa | Đã đọc ContentRevision/editor/time đã lưu; chưa có bằng chứng trace edit qua API/AI thật. Không triển khai writer AI/authoring/minor edit trong endpoint đọc này |
| Nguồn lịch sử | Chỉ hợp ba nguồn nêu trên; Submit cần audit liên kết; chưa đọc độc lập ApprovalDecision/ReviewComment/RevalidationRecord hoặc chứng minh audit capture đầy đủ toàn hệ thống |
| Dữ liệu cũ | Trường chưa lưu giữ null; không backfill hoặc đoán quan hệ |
| Contract/FE | DTO đã cụ thể và đồng bộ OpenAPI/runtime; chưa có Owner/FE acceptance hoặc FE flow evidence, inventory giữ IN_PROGRESS |
| Phạm vi event | Jira yêu cầu trace review và chỉnh sửa liên quan; taxonomy field-level để giới hạn thêm các loại audit của version chưa được Owner chốt |
| CI/review/deploy | Chưa deploy API-121; chưa có bằng chứng remote CI/review đáp ứng DoD cho thay đổi này, chưa đủ điều kiện đóng LIV-146. Parent Story/Flow 1 cần nghiệm thu end-to-end riêng |

## Nguồn đối chiếu

Confluence chỉ dùng **phiên bản do TIỀN HUỲNH PHẠM HỮU publish**, đã kiểm tra
version author và nội dung phiên bản đọc lại qua Atlassian ngày 01/12/2026. Publish không tự đồng nghĩa
contract đã nghiệm thu; giữ đúng trạng thái của từng tài liệu.

| Nguồn | Phiên bản / người publish / thời gian UTC | Nội dung áp dụng |
| --- | --- | --- |
| [Jira LIV-146](https://huutiense25.atlassian.net/browse/LIV-146) | Reporter/assignee HAI NGUYEN XUAN; updated 27/11/2026 07:01:51 UTC+7; đọc lại 01/12; In Progress, 0 comments | Scope và từng AC được đối chiếu ở bảng đầu; trạng thái Jira không phải bằng chứng runtime |
| [LD-API-001](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=11337744&pageVersion=2) | v2/catalog v0.4; TIỀN HUỲNH PHẠM HỮU, 24/10/2026 14:57:37 UTC | API-121, ReviewHistoryView, DOCUMENT_SCOPE; catalog còn candidate |
| [REQ-07 SRS](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3702801&pageVersion=3) | v3; TIỀN HUỲNH PHẠM HỮU, 19/10/2026 19:10:36 UTC | FR-REV-004 trace AI/human edits và previous review actions; FR-REV-011 latest normalized status; bản candidate. Không dùng v4 do người khác publish |
| [LD-ARCH-003](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=10190849&pageVersion=1) | v1; TIỀN HUỲNH PHẠM HỮU, 22/10/2026 18:11:27 UTC | S04 sở hữu document/review/history; không cross-service SQL; không dùng v2 do người khác publish |
| [LD-ARCH-005](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=10715150&pageVersion=1) | v1; TIỀN HUỲNH PHẠM HỮU, 23/10/2026 15:15:02 UTC | Logical isolation/resource scope; physical isolation design vẫn G2 candidate |
| [GOV-04 Decision Log](https://huutiense25.atlassian.net/wiki/pages/viewpage.action?pageId=3112962&pageVersion=9) | v9; TIỀN HUỲNH PHẠM HỮU, 18/10/2026 10:02:28 UTC | Document kế thừa repository access; bảo toàn history/audit; quản lý thay đổi phạm vi |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md), [Standards v3](../engineering/LivingDocs_Backend_Engineering_Standards_v3.md) | Repository snapshot 13/11/2026; Project Owner/Leader sở hữu quyết định | Layer/service interface, JPA/Flyway/RLS, DTO/mapper, success envelope, RFC 9457; Master giữ nguyên |
| [Gitflow](../gitflow.md), Flow 1 local | Bản repo/local, đối chiếu ngày 01/12 | Task branch, API mapping, quy trình kiểm chứng |

Đã đối chiếu Master LD-D02–06, D10–12, D17 với layer/JPA/Flyway/RLS,
auth, DTO/mapper, success envelope, Problem và test boundaries. Master giữ nguyên
blob `938096139242e80ea5ec3147ab0434fda3bce538`.
Nguồn Confluence có author/version xác minh được qua Atlassian; publish/candidate
không tự đồng nghĩa nghiệm thu độc lập. Evidence local do Codex thực hiện, chưa thay QA/Owner acceptance.
