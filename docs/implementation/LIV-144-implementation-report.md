# LIV-144 — API-115 Staff Review Queue

Kiểm chứng local: **04/12/2026, Asia/Bangkok (UTC+7)**.
Branch: `feature/LIV-144-s04-staff-review-queue`.
Đã nhận `origin/develop` tại `0624260106ed8d18616254d6eb769c27b297a49b`,
merge `4e99bac`. Báo cáo ghi nhận kiểm chứng local; remote CI được đánh giá riêng trên commit bàn giao.

**API-115 đã chạy được với S01/S02 thật cho tài liệu có repository.**
Không dùng SQL để cấp quyền, đánh dấu grant VERIFIED, tạo document/version hoặc gán severity trong lượt tích hợp này.
JWT lấy bằng Login; document và Draft tạo qua API-100/105; Submit qua API-113.
SQL chỉ đọc trạng thái và đếm dữ liệu để kiểm chứng. DB được sao lưu trước khi chạy.
Bằng chứng: [LIV-144-test-evidence.json](LIV-144-test-evidence.json).

## Luồng hiện tại và phần chuẩn bị cho S03

Luồng đang được kiểm chứng là **Developer tạo Draft thủ công rồi chạy document lifecycle**:

```text
API-100 tạo document → API-105 tạo Draft có nội dung và source binding
  → API-113 Submit → API-115 Staff Queue
  → API-120 Return → API-113 Submit lại → trở lại queue
  hoặc API-120 PASS → Manager Approval → rời Staff Queue
```

API-105 không cần S03 tạo Drift Issue trước khi có Draft. Candidate thủ công chưa có kết quả drift
thì `driftSeverity=null`; không suy ra LOW. **S03 chưa cung cấp severity không chặn luồng thủ công này**.
API-120 đã nhận được version/evidence/source binding từ API-105 trong lượt live nêu dưới,
với giới hạn PASS chạy trên runtime API-120 riêng. API-116 là bước đọc context cần kiểm chứng riêng;
sơ đồ trên mô tả đoạn lifecycle đã chạy, không tuyên bố toàn bộ màn hình review hay Flow 1 đã nghiệm thu.

Điểm nối dự kiến cho pipeline tự động được giữ ở ranh giới tạo/cập nhật candidate S04:

- S04 tiếp tục sở hữu document/version, content, source binding và lifecycle. Candidate do pipeline
  cung cấp phải vào state hợp lệ và đi qua cùng Submit/Review guards; không bỏ qua Staff Review.
- Adapter đầu vào tương lai phải xác thực service caller, tenant/workspace/repository và ánh xạ đúng
  candidate/version/source SHA. Không dùng endpoint dành cho Developer như một service contract đã được chốt.
- Severity là metadata tùy khả dụng. Chỉ nhận kết quả có provenance và đúng version/source;
  thiếu hoặc chưa được đánh giá thì giữ NULL. Không lấy severity của một issue bất kỳ theo documentId.
- API-115 tiếp tục đọc read model S04, không gọi mạng tới S03 cho từng dòng queue.
  Khi contract tự động được hoàn thiện, adapter cập nhật metadata theo transaction/RLS và quy tắc retry/idempotency.
- Đây là thiết kế điểm nối để hoàn thiện với S03/S04; chưa ban hành API/event mới hoặc tự chốt quy tắc
  nhiều issue, đồng bộ source và thời điểm snapshot.

## Phạm vi và hành vi

`GET /api/v1/review-queue` trả `SuccessResponse<ReviewQueueView>` với code
`REVIEW_QUEUE_LOADED`; `data={items,page,size,totalElements}`.
Chỉ đọc candidate `IN_REVIEW / STAFF_REVIEW` trong scope được cấp.

| Yêu cầu | Hành vi hiện tại | Kiểm chứng |
| --- | --- | --- |
| Queue canonical | Draft chưa Submit không xuất hiện; Submit xuất hiện; PASS/Return rời queue; Submit lại xuất hiện theo receipt mới nhất | Đã chạy với API và dịch vụ thật |
| Filter | AND giữa workspace, repository, template, severity và khoảng submission inclusive; scope áp trước pagination/count | Filter scope/ngày, template không tồn tại, severity chưa có dữ liệu: live; metadata template/severity có giá trị: component |
| Sort | REPOSITORY, TEMPLATE, DRIFT_SEVERITY, SUBMISSION_DATE; ASC/DESC; NULL cuối; `versionId ASC` phá hòa | 8 tổ hợp sort/direction đọc lặp ổn định: live; thứ tự mức severity có giá trị: component |
| Pagination | Mặc định page 0, size 20, submission DESC; max size 100, query timeout 2000ms cấu hình được | Live có count ổn định, trang khác nhau, trang vượt kết quả rỗng; đây là query budget, chưa phải load/SLA acceptance |
| Query validation | Sai kiểu/enum/ngày, khoảng ngày ngược, query lạ/lặp/rỗng, size/page/offset sai trả 400 Problem | 12 query lỗi đã chạy live |
| Read-only | GET và các lần từ chối không ghi version, submission, decision, audit hoặc content revision | Đọc DB trước/sau nhóm kiểm tra live: không đổi |

## Auth và ranh giới service

```text
JWT đăng nhập S01 → Gateway và S04 xác minh
  → S01 API-038 access context
      → S02 xác minh effective repository binding
  → S04: STAFF + DOCUMENT_READ + WORKSPACE_VIEW trong cùng grant
  → tenant RLS + workspace/repository scope → query/count → DTO
```

Queue dùng `StaffReadAccessResolver` và transport `S01AccessContextClient` chung.
Repository phải thuộc `repositoryIds` của đúng workspace grant; không ghép quyền giữa các grant.
Không tin role/scope do client tự gửi. API-038 chạy trước transaction S04.
Thiếu grant Staff đủ quyền hoặc filter workspace/repository ngoài quyền trả `403 REVIEW_FORBIDDEN`.
Chỉ mở quyền đọc cho Staff theo phạm vi đã chốt; mở rộng vai trò cần quyết định riêng.

API-115 là GET: **không gọi fresh API-039, không xin Service JWT và không gọi trực tiếp API-070**.
S02 là dependency gián tiếp khi S01 tính quyền repository.
API-039 và source validation của các mutation trong luồng test không trở thành nghiệp vụ của queue.

Service giữ `@Transactional(readOnly=true, isolation=REPEATABLE_READ)` để content/count cùng snapshot.
Tenant và statement timeout là transaction-local trên cùng Hibernate connection.
View `document.staff_review_queue` dùng `security_invoker=true`; nguồn dữ liệu thuộc schema S04.
Migration V1–V9 được runtime xác thực; không sửa migration đã áp dụng.
Submission time/actor lấy receipt mới nhất; legacy thiếu receipt giữ NULL.

## Bổ sung trong đợt này

- Đồng bộ develop vào đúng branch; giải quyết conflict Compose bằng cách giữ cả cấu hình queue và cấu hình mới.
- Loại nhóm khóa `livingdocs.authorization.*` bị trùng trong `PostgresTestSupport` sau auto-merge.
  Lỗi trùng khóa làm test không khởi tạo được; lượt verify sau sửa đã PASS.
- Thêm [test_api115_live_flow.py](../../scripts/test_api115_live_flow.py) và
  [collection live](../../tests/postman/liv144-review-queue-live.postman_collection.json).
  Runner chỉ Login/gọi API và đọc DB; không provision authority hoặc seed candidate bằng SQL.
- Gắn nhãn rõ harness/collection fixtures cũ để không dùng làm bằng chứng tích hợp thật.

Endpoint đã tồn tại trước đợt này. Không mở rộng policy, thêm nguồn severity giả hoặc kéo adapter mutation vào queue.

## Kết quả kiểm chứng

| Kiểm tra | Kết quả / giới hạn |
| --- | --- |
| S04 `mvn -B -ntp verify` | **255 tests PASS**, 0 failure/error/skip; JAR build thành công 10:46:08 UTC+7. Component dùng PostgreSQL thật và authority test riêng, không tính là S01/S02 live |
| Luồng dịch vụ thật | **68 checks PASS**, gồm kiểm tra tiên quyết và kết quả Newman; không phải 68 HTTP requests |
| Newman live | **10 requests / 40 assertions PASS**, không pending/failed; chỉ gọi queue trên dữ liệu tạo qua API |
| Auth live | Staff hợp lệ đọc được; Developer bị từ chối; account không tenant và Staff không có effective repository access bị từ chối; filter scope ngoài quyền bị từ chối |
| JWT live | Thiếu/sai JWT trả 401 ở Gateway và direct S04. **Direct S04 đúng Problem; Gateway thiếu body**, chưa đạt global error-envelope conformance |
| OpenAPI | **6 YAML specifications PASS**; Springdoc/DTO/envelope có component coverage |
| Gateway static | **128 catalogued APIs / 104 exact method+path / 26 groups PASS**, không expose internal; kiểm tĩnh khác kiểm runtime |
| RLS/failure | Component bao phủ tenant isolation/pool reuse, timeout bằng table lock và recovery, lỗi authority và malformed authority; chưa chạy live revoke/outage/load trong đợt này |

Queue, authoring và Return/resubmit chạy trên build LIV-144 `4e99bac` với bản sửa cấu hình test nêu trên.
Riêng **PASS dùng runtime API-120 độc lập**, baseline `faf5383`, cùng DB canonical/S01/S02 thật;
queue được đọc qua Gateway vào S04 LIV-144. Không coi đây là PASS chạy trên một build LIV-144 duy nhất.
Peer kiểm thử đã dừng sau khi hoàn tất. S04 LIV-144 giữ **0.5 CPU / 512 MiB**, dùng lại S01/S02/Gateway/DB hiện có.

| Candidate tạo qua API | DB cuối lượt | Kết quả queue |
| --- | --- | --- |
| `a31f2db5-a83a-4628-85d0-d4bd32b0cd47` | STAFF_REVIEW, revision 3; 2 submissions, 1 decision, 5 document audits, 1 content revision | Có sau Return rồi Submit lại |
| `efff24a2-e66f-44cb-baf0-dc90b5e629a2` | MANAGER_APPROVAL, revision 2; 1 submission, 1 decision, 4 document audits, 1 content revision | Không còn sau PASS |

Source SHA thực tế trong hai Draft: `50b81213ed069570f6011e4a2b78bc26111a4845`.
Audit count gồm cả document creation; không chỉ đếm riêng thao tác review.

Chạy lại với môi trường private và dữ liệu đầu vào đã được cấp quyền:

```powershell
python scripts/test_api115_live_flow.py --environment <PRIVATE.environment.json> --ca-file <trusted-ca.crt> --output backend/document-governance-service/target/liv144-live.json --newman
```

Các biến bắt buộc và điều kiện chuẩn bị nằm trong runner. Mỗi lượt tạo hai document/Draft riêng bằng API;
không tự sửa role/grant hoặc restart dependency. `passDecisionBase` là tùy chọn, phải chỉ runtime API-120 thực có source adapter.
Private environment, backup và credential reference nằm ngoài Git; evidence JSON không chứa password/JWT/private key.

## Giới hạn còn lại

| Phần | Trạng thái / ảnh hưởng |
| --- | --- |
| S01 → S02 cho repository thật | Lượt live hiện tại đã đọc được effective access và hoàn tất luồng queue. Không còn ghi thiếu endpoint/key/grant là blocker chung. Chưa chứng minh mọi revoke/outage hoặc SLA |
| Severity S03 → S04 | **Chờ phần tích hợp pipeline tự động; không chặn lifecycle Draft thủ công qua API-105**. Đã tìm thấy engine và persistence severity trên nhánh S03 `feature/LIV-127-drift-classification`, commit `e0162d1`; chưa thấy read controller/API-083, HTTP/Kafka adapter cung cấp severity hoặc consumer ghi snapshot S04 trong 49 remote refs đã rà. Queue giữ NULL; chưa nghiệm thu filter severity có dữ liệu sản phẩm thật |
| Repository-free | S04 có logic đọc theo workspace; chưa kiểm chứng live workspace không có effective repository grant mà vẫn được S01 cấp DOCUMENT_READ. API-100/105 dùng ở đây tạo tài liệu có repository; không dùng kết quả đó chứng minh repository-free |
| Gateway | Thiếu Problem body khi Gateway tự chặn JWT bằng 401. S04 trả đúng; cần sửa ở Gateway theo task tương ứng |
| API-120 trên cùng build | PASS đã kiểm chứng qua runtime mutation riêng. Build queue không tự có thêm adapter API-120 vì test này; cần tích hợp release tương ứng khi nghiệm thu một runtime toàn chuỗi |
| Nghiệm thu | Chưa có FE, performance/load, live grant revoke/outage, remote CI hay Owner acceptance. Lượt này không thay kiểm thử API-116 hoặc toàn Flow 1 |

Có thể đưa backend API-115 trong phạm vi Staff đi review với các bằng chứng trên;
không tuyên bố toàn Flow 1, nguồn severity sản phẩm hoặc Jira Done đã hoàn tất.

Kiểm tra điều kiện bàn giao ngày 04/12: artifacts được ghi hash trong evidence vẫn khớp,
`git diff --check` không có lỗi. Backend đã có cơ sở để reviewer đánh giá;
**Ready for review theo Gitflow vẫn cần PR base develop và required CI PASS trên commit bàn giao**.
Kết quả local trong báo cáo không chứng minh các điều kiện remote này đã hoàn tất.
Hai thay đổi ignore local không thuộc phần bàn giao feature. FE/Owner contract acceptance
và các giới hạn tích hợp nêu trên vẫn phải được công khai, không coi local PASS là Jira Done.

## Đối chiếu severity trên các nhánh

Ngày 04/12/2026 đã fetch `origin` và rà **49 remote refs** hiện có, nhóm theo tree/blob để
đối chiếu source S03, event contracts và các vị trí đọc/ghi severity trong S04.
Nhánh S03 có implementation liên quan là `feature/LIV-127-drift-classification`,
head `e0162d1b5cd381cecc5f315b4a6f822c2fcc44f1`, tác giả Git `nhanhehehe`,
26/11/2026 19:30:08 UTC+7. Đây là bằng chứng source ở nhánh khác, chưa phải release tích hợp.

| Phần tìm thấy | Kết luận cho API-115 |
| --- | --- |
| `ImpactClassifier`, `AnalysisResultWriterServiceImpl`, `DriftIssueEntity` | S03 đã có tính và lưu `severityStatus`/`severity`; không còn mô tả S03 nói chung là chỉ có scaffold. Develop/LIV-144 hiện vẫn chỉ chứa scaffold S03 |
| S03 persistence có `tenantId`, `workspaceId`, `repositoryConnectionId`, `documentId`, `documentVersion` dạng chuỗi, `bindingId`, `claimId`, `lastObservedSha` | Có dữ liệu nền để thiết kế liên kết; chưa đủ để coi `documentVersion` là UUID `document_version_id` của S04 hoặc ghi severity vào candidate chỉ dựa trên documentId |
| `DocumentMappingPort.lookupBySourceKeys(...)` | Interface tra cứu từ S03 sang S04 để lấy document bindings/claims; **không phải API trả severity từ S03 cho queue**, chưa có adapter thực tương ứng |
| API-083 / `DriftIssueView` | OpenAPI trên nhánh S03 vẫn CANDIDATE; không tìm thấy controller cung cấp endpoint. Không cấu hình S04 gọi một endpoint chưa được triển khai |
| README S03 mục M6.3 | Ghi rõ `BLOCKED_FOR_INTEGRATION`: HTTP/Kafka adapters, worker và read controllers chờ hoàn thiện contract. Source tree phù hợp với giới hạn này |

Để bổ sung severity từ pipeline S03 sau này cần giải quyết các phần sau; đây không phải điều kiện
để Developer tạo Draft, Submit và Staff Review tài liệu thủ công:

1. **S03 cung cấp kết quả qua giao tiếp thật:** read API hoặc event đã thống nhất, với scope/auth,
   trạng thái severity đã được đánh giá, document/version/source binding và provenance.
2. **S03/S04 xác định mapping:** ý nghĩa `documentVersion`, liên kết tới candidate S04,
   `documentBoundSha`/`evaluatedTargetSha`/`lastObservedSha`, kết quả đến muộn và trường hợp nhiều issue.
   Chưa có quyết định cho phép tự lấy mức cao nhất hoặc dùng severity của SHA khác.
3. **S04 triển khai adapter/consumer và cập nhật snapshot:** đúng tenant/version/source, giữ transaction/RLS,
   xử lý retry/idempotency theo giao tiếp đã chọn; kiểm chứng S03 tạo kết quả thật → queue đọc/filter được.

Chưa map code trong đợt rà nhánh này vì thiếu giao tiếp chạy thật và semantics mapping nêu trên.
Không merge toàn bộ engine S03 vào branch queue, đọc chéo schema `intelligence` hoặc dùng SQL/fixture
để thay đường tích hợp. Kết quả 68 live checks và Newman ở trên không bao gồm severity có giá trị từ S03.

Nguồn kiểm tra trực tiếp:
[README S03 tại commit đã rà](https://github.com/huutienSE/LivingDocs/blob/e0162d1b5cd381cecc5f315b4a6f822c2fcc44f1/backend/source-intelligence-service/README.md#L110),
[DocumentMappingPort](https://github.com/huutienSE/LivingDocs/blob/e0162d1b5cd381cecc5f315b4a6f822c2fcc44f1/backend/source-intelligence-service/src/main/java/com/livingdocs/analysis/port/DocumentMappingPort.java),
[LIV-127](https://huutiense25.atlassian.net/browse/LIV-127).
Jira đọc lại 04/12: assignee Nhân, status To Do, updated 22/11/2026 19:41:47 UTC+7;
trạng thái Jira không phủ nhận code có trên nhánh và cũng không chứng minh code đã nghiệm thu.
Các nguồn implementation do thành viên công bố được dùng để xác định phần đã viết;
không coi README/PR hoặc interface Java là quyết định contract đã được Owner phê duyệt.

## Nguồn và mức xác thực

| Nguồn | Tác giả / phiên bản / thời gian / nơi đăng | Cách sử dụng và giới hạn |
| --- | --- | --- |
| [LIV-144](https://huutiense25.atlassian.net/browse/LIV-144) | Jira; HAI NGUYEN XUAN; updated 23/11/2026 14:48:53 UTC+7 | Đọc lại qua Atlassian 04/12; scope/AC In Progress; không thay runtime evidence |
| [LD-API-001](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/11337744) | Bản Owner TIỀN HUỲNH PHẠM HỮU công bố: Confluence **v2**, 24/10/2026 14:57:37 UTC | Đã đọc đúng historical version và xác minh authorId; API-115/STAFF_SCOPE. Latest v3 do thành viên khác publish không được dùng thay bản Owner |
| [REQ-07 SRS](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/3702801) | Cùng Owner; Confluence **v3**, 19/10/2026 19:10:36 UTC | Đã đọc historical version/authorId; FR-REV-001/002. Latest v4 do thành viên khác publish; candidate không đồng nghĩa nghiệm thu |
| [REQ-02 RBAC](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/3670017) | Cùng Owner; Confluence **v6**, 19/10/2026 18:05:36 UTC | Đọc lại 04/12; requirement-level scope, chưa tự mở quyền đọc vai trò ngoài Staff |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md) | Snapshot repo 13/11/2026; Project Owner/Leader | Đối chiếu LD-D02–06, D10–12, D17; **giữ nguyên**, blob `938096139242e80ea5ec3147ab0434fda3bce538` |
| [Gitflow](../gitflow.md), [Flow 1](flow1/README.md), canonical OpenAPI/source/migrations | Repository hiện hành; develop `0624260`, LIV-144 merge `4e99bac` | Flow 1 xác định API-115 ↔ LIV-144; source/hash/log/readback trong evidence phân biệt implementation, component và live. Không dùng tài liệu tổng hợp làm bằng chứng runtime |

Nguồn Confluence do Owner công bố được xác minh metadata và nội dung qua Atlassian;
không suy ra mọi contract candidate đã được Owner phê duyệt field-level.
Kết quả local chưa thay QA, CI hoặc quyết định nghiệm thu của Owner.
