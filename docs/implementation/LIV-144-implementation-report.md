# LIV-144 — API-115 Staff Review Queue

Người rà soát và tổng hợp: Codex. Kiểm chứng local: **01/12/2026, Asia/Bangkok (UTC+7)**.
Branch: `feature/LIV-144-s04-staff-review-queue`.
Đã đồng bộ `origin/develop` tại `2efd43eeaa35282a57d779f7f5557a8b6129f0fb`
bằng merge commit `5f10899509955a4d40bf2a48f71806287952fbdf`.
Báo cáo phản ánh code và bằng chứng local, chưa xác nhận deploy, remote CI hoặc Jira Done.

## Phạm vi đã triển khai

`GET /api/v1/review-queue` đọc PostgreSQL S04, trả
`SuccessResponse<ReviewQueueView>` với code `REVIEW_QUEUE_LOADED`,
`data={items,page,size,totalElements}`. View chỉ lấy candidate
`IN_REVIEW / STAFF_REVIEW`. GET không ghi state, revision, receipt, decision hoặc audit.

| Yêu cầu LIV-144 | Triển khai / trạng thái |
| --- | --- |
| Queue canonical | JPA đọc view `document.staff_review_queue`; candidate Submit xuất hiện, PASS/Return rời queue, resubmit xuất hiện lại theo state hiện hành. Chuỗi chuyển trạng thái đã kiểm thử ở mức component; toàn tuyến service thật còn chờ. |
| Filter | Kết hợp AND: workspace, repository connection, `templateId`, drift severity, khoảng Submit inclusive. Scope áp trong SQL trước pagination/count. |
| Sort | REPOSITORY, TEMPLATE, DRIFT_SEVERITY, SUBMISSION_DATE; ASC/DESC. Repository/template theo UUID; severity LOW < MEDIUM < HIGH < CRITICAL; NULL cuối; tie-break `versionId ASC`. |
| Pagination/budget | Mặc định page 0, size 20, submission date DESC; max size 100, timeout 2000ms cấu hình được. Offset vượt khả năng JPA bị 400. Đây là query budget server, chưa phải performance acceptance. |
| Query validation | Sai kiểu/enum/ngày, khoảng ngày ngược, tham số lạ/lặp/rỗng trả 400. Queue/page rỗng hợp lệ trả 200 với total đúng scope. |
| Contract | DTO cụ thể, MapStruct, Springdoc và canonical OpenAPI; Gateway có GET allowlist. Inventory giữ IN_PROGRESS, chờ review contract/FE. |

## Auth và tích hợp S01 hiện tại

```text
JWT S01 → Gateway/S04 verify
  → S01 API-038 access context
      → S02 binding verification đối với repository grant
  → S04 Staff read policy
  → transaction read-only + tenant RLS
  → scoped query/count → DTO → SuccessResponse
```

S04 kiểm chữ ký, issuer, audience, expiry và Identity subject của JWT.
`ReviewQueueAccessResolver` dùng `S01AccessContextClient`, không lấy quyền từ
header do client cung cấp hoặc tin quyền cũ trong JWT.
Trong cùng workspace grant phải có `STAFF + DOCUMENT_READ + WORKSPACE_VIEW`;
candidate có repository phải thuộc `repositoryIds` của chính grant đó.
Không ghép workspace của grant này với repository của grant khác.
Filter workspace/repository ngoài quyền trả 403. Vai trò khác Staff chưa được mở quyền đọc, chờ PO chốt.

API-115 là read: không yêu cầu DOCUMENT_STAFF_REVIEW, không gọi fresh API-039,
không xin Service JWT và không gọi trực tiếp S02 source validation.
API-038 hoàn tất trước transaction DB S04.

Sau cập nhật S01 trên develop, repository grant chỉ đóng góp quyền khi có binding
S02 ACTIVE đúng tenant/workspace/repository và đúng verified binding revision.
S01 loại DOCUMENT_* khi workspace không còn repository grant hiệu lực;
API-038 có thể vẫn trả 200 nhưng không còn DOCUMENT_READ.
S04 khi không có grant Staff đủ quyền trả `403 REVIEW_FORBIDDEN`, không bỏ qua kiểm quyền.
Nếu còn quyền ở repository khác, query tiếp tục lọc theo tập repository hiệu lực.

Repository-free candidate được phép đọc trong workspace của grant Staff đủ quyền.
Tuy nhiên, S01 hiện loại DOCUMENT_READ nếu workspace không có repository grant hiệu lực;
do đó quyền đọc repository-free cho workspace không có repository hiệu lực
**chưa được chứng minh toàn tuyến**, cần S01 chốt coverage.
Không áp giới hạn fresh authorization của mutation thành lỗi 503 cho queue GET.

## Persistence và tính nhất quán

- Service interface/implementation; `@Transactional(readOnly=true, isolation=REPEATABLE_READ)`.
  Content và count dùng cùng snapshot. Tenant context và statement timeout là transaction-local
  trên cùng Hibernate connection; RLS được giữ khi tái sử dụng connection.
- `V5__staff_review_queue.sql` là migration bổ sung, không sửa V1–V4:
  nullable `drift_severity`, constraint enum, index candidate/receipt và view
  `security_invoker=true`. App có SELECT trên view; nguồn dữ liệu đều trong schema S04.
  Tổng 5 migration, 13 bảng RLS.
- Submission time/actor lấy receipt mới nhất theo resulting revision.
  Legacy không có receipt giữ NULL, không thay bằng version creation time.
- Severity NULL nghĩa là chưa biết; không đổi thành LOW, không tự tính AI confidence.
  Cột read model chưa chứng minh contract truyền severity S03 → S04 đã hoàn tất.
- Success có `Cache-Control: no-store`, correlation header.
  Lỗi RFC 9457/stable code/correlationId: 400 query; 401 JWT; 403 quyền/scope;
  405/406 HTTP; 500 persistence/timeout; 503 API-038 unavailable/malformed.
  Không lộ SQL, upstream body hoặc credential.

Các file chính thuộc `backend/document-governance-service/src/main/java/com/livingdocs/document/`:
`controller/ReviewQueueController.java`, `security/ReviewQueueAccessResolver.java`,
`service/impl/ReviewQueueServiceImpl.java`, `entity/ReviewQueueEntry.java`,
`repository/ReviewQueueJpaRepository.java`, `mapper/ReviewQueueMapper.java`,
các DTO query/response, `config/ReviewQueueProperties.java` và exception handler.

## Thay đổi trong đợt đồng bộ

1. Nhận develop/S01 hiện tại vào đúng nhánh LIV-144, giữ nghiệp vụ API-115.
2. Pin namespace `livingdocs.authorization.*` trong `PostgresTestSupport`
   vào authority test server hiện có, tránh component test đọc cấu hình authority
   từ môi trường phát triển. Đây là cấu hình test; không phải tích hợp S01/S02 live.
3. Compose truyền đủ 5 biến riêng của queue vào S04:
   `S01_REVIEW_QUEUE_ACCESS_CONTEXT_URI`, `S04_REVIEW_QUEUE_ALLOW_INSECURE_HTTP`,
   `S04_REVIEW_QUEUE_DEFAULT_PAGE_SIZE`, `S04_REVIEW_QUEUE_MAX_PAGE_SIZE`,
   `S04_REVIEW_QUEUE_QUERY_TIMEOUT_MS`.
   Giữ default 20/100/2000ms; HTTP chỉ là ngoại lệ mạng Compose local.
   Môi trường triển khai phải cấu hình HTTPS theo transport policy.

## Kiểm chứng ngày 01/12/2026

| Kiểm tra | Kết quả | Bằng chứng / ranh giới |
| --- | --- | --- |
| S04 `mvn -B -ntp verify` | **PASS: 115 tests, 0 failure/error/skip**, JAR build thành công 14:03:34 UTC+7 | `backend/document-governance-service/target/liv144-s01-v9-verify-complete.log` |
| Queue suites trong lượt verify trên | **PASS: 13 tests** (11 API integration + 2 service), đã nằm trong 115 | Surefire ReviewQueueApiIntegrationTest/ReviewQueueServiceTest; không cộng lại các XML cũ còn lưu từ nhánh khác |
| Canonical OpenAPI | **PASS: 6 YAML specifications** | openapi-spec-validator; kiểm schema tĩnh |
| Gateway routes | **PASS: 122 catalogued APIs, 99 exact method/path, 23 groups; no internal exposure** | `scripts/validate_gateway_openapi.py`; kiểm tĩnh |
| Compose | **PASS** cấu hình và cả 5 biến queue override tới đúng S04 environment | Render Compose JSON với giá trị kiểm tra khác default, không in secret, không khởi động/deploy service |
| Toàn tuyến Gateway → S01 hiện tại → S02 thật → S04 | **BLOCKED** | Chưa có cấu hình endpoint/credential reference/repository connection S02 thật được xác minh cho môi trường chạy này |
| FE / remote CI / Owner acceptance | **NOT RUN / chưa nghiệm thu trong đợt này** | Component PASS không thay các gate này |

Component tests dùng PostgreSQL/RLS thật, JWT ký bằng test key và authority/source
test adapters có ghi nhãn. Bao phủ query/filter/sort/count, scope grants theo từng cặp,
tenant isolation/pool reuse, timeout bằng table lock và recovery, metadata nullable,
HTTP errors, Springdoc và Submit → queue → PASS/Return.
Kết quả này không chứng minh grant lifecycle S01/S02 hay source validation thật.

Collection: [liv144-review-queue.postman_collection.json](../../tests/postman/liv144-review-queue.postman_collection.json).
Runner: [test_api115_s01_integration.py](../../scripts/test_api115_s01_integration.py).
Runner hiện có dùng SQL setup grants `OPERATOR_ATTESTED` theo baseline cũ;
chưa đáp ứng verified binding lifecycle S01 hiện tại.
Không chạy lại runner để tuyên bố tích hợp thật khi chưa có S02.
Khi có môi trường thật, cần chuẩn bị grant qua lifecycle hợp lệ và chạy lại collection.

Bằng chứng lịch sử 27/11: `target/api115-s01-integration.json` ghi 10 runner checks,
23 requests / 79 assertions trên Gateway/S01/S04 baseline lúc đó.
SQL fixtures đã tham gia setup; kết quả cũ **không phải PASS của baseline S01 hiện tại**
và không xác nhận S02, FE hoặc toàn Flow 1.

## Giới hạn và điều kiện nghiệm thu còn lại

| Phần chờ | Tác động / điều kiện hoàn tất |
| --- | --- |
| S01 → S02 binding thật | Cần S02 endpoint, service authentication/credential reference và repository connection thật; grant ACTIVE/VERIFIED đúng revision. Kiểm tra cả revoke/inactive/unavailable trước khi tuyên bố auth toàn tuyến PASS. Queue GET không cần thêm API-039 hoặc source adapter. |
| Quyền repository-free | S04 đọc theo workspace, nhưng quyền DOCUMENT_READ upstream khi không có repository grant hiệu lực cần được S01/Owner chốt và kiểm chứng. Không tự cấp quyền bù tại S04. |
| Severity S03 → S04 | Chưa có contract/adapter đã kiểm chứng cho dữ liệu severity thật. Cần provenance, liên kết candidate/source SHA, quy tắc nhiều DriftIssue và snapshot/cập nhật. Không tự lấy mức cao nhất. Filter/sort hiện chỉ chứng minh trên dữ liệu DB kiểm thử. |
| Submit / PASS / Return → queue toàn tuyến | Đã có component evidence. Cần chạy lại bằng S01/S02 thật; PASS có dependency source validation của mutation, không phải dependency trực tiếp của GET queue. |
| Vai trò đọc bổ sung | Developer/Manager/Technical Lead chờ PO; policy hiện hành Staff trước. |
| Contract/FE, performance, CI/review | Cần Owner/consumer chốt DTO/query, FE acceptance, load/budget acceptance và CI/review theo DoD. Backend report không xác nhận UI đã triển khai. |

“Producer severity” là phía cung cấp kết quả drift có provenance; không mặc định yêu cầu
một Kafka producer riêng cho API-115. Phần queue chỉ đọc/filter/sort giá trị S04 lưu;
không triển khai engine S03, consumer hoặc thuật toán tổng hợp khi contract chưa chốt.

## Nguồn và mức xác thực

| Nguồn | Tác giả / phiên bản / nơi đăng | Xác thực và giới hạn |
| --- | --- | --- |
| [LIV-144](https://huutiense25.atlassian.net/browse/LIV-144) | Jira; reporter/assignee HAI NGUYEN XUAN; updated 23/11/2026 14:48:53 UTC+7 | Đọc lại qua Atlassian 01/12; scope/AC hiện hành, In Progress; không chứng minh runtime. |
| [LD-API-001](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/11337744) | Owner TIỀN HUỲNH PHẠM HỮU; Confluence v2, catalog v0.4; 24/10/2026 14:57:37 UTC | Xác minh author/version qua Atlassian 01/12; API-115/path/STAFF_SCOPE. Nội dung là contract candidate, chưa tự thành field-level approval. |
| [REQ-07 SRS](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/3702801) | Cùng Owner; Confluence v3, 19/10/2026 19:10:36 UTC | Xác minh bản Owner 01/12; FR-REV-001/002. Trạng thái FINAL CANDIDATE trong nguồn không đồng nghĩa QA nghiệm thu. |
| [REQ-02 RBAC](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/3670017) | Cùng Owner; Confluence v6, 19/10/2026 18:05:36 UTC | Xác minh bản Owner 01/12; quyền đọc vai trò khác cần chốt với STAFF_SCOPE của catalog. |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md) | Repository, snapshot 13/11/2026; chủ sở hữu quyết định Project Owner/Leader | Đối chiếu LD-D02–06, D10–12, D17: layered/JPA/Flyway/RLS, DTO, auth, envelope và phân biệt component/E2E. Tài liệu giữ nguyên; blob `938096139242e80ea5ec3147ab0434fda3bce538`. |
| S01/S04 source và migration | Git develop `2efd43e`, merge `5f10899`; S01 AccessContextServiceImpl và S04 queue use case/read view | Bằng chứng implementation hiện tại; thiếu binding loại quyền thay vì tự suy ra truy cập. Source không thay runtime cross-service evidence. |
| [Gitflow](../gitflow.md), [Flow 1](flow1/README.md) | Repository; Flow 1 là tài liệu tổng hợp/mapping công việc | Đối chiếu API-115 ↔ LIV-144 và branch scope; không dùng tài liệu tổng hợp làm bằng chứng runtime. |

Chỉ dùng các phiên bản Confluence do Owner nêu trên công bố làm nguồn đối chiếu.
Các nguồn nội bộ có provenance/metadata kiểm tra được; không có căn cứ tuyên bố mọi
candidate đã được phê duyệt độc lập. Evidence runtime trong đợt này do Codex chạy local,
chưa thay QA/Owner review.
