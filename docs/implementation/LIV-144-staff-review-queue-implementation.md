# LIV-144 — API-115 Staff Review Queue

Kiểm chứng local ngày **04/12/2026, Asia/Bangkok (UTC+7)**.
Branch: `feature/LIV-144-s04-staff-review-queue`.
Baseline develop `0624260`, merge `4e99bac`; phần bổ sung kiểm thử được ghi tại `2a1d0a8`.
Báo cáo chỉ xác nhận phạm vi API-115; local PASS chưa thay CI, review hoặc nghiệm thu.

## Phạm vi triển khai

`GET /api/v1/review-queue` đọc candidate `IN_REVIEW / STAFF_REVIEW` từ PostgreSQL S04,
trả `SuccessResponse<ReviewQueueView>` với code `REVIEW_QUEUE_LOADED`,
`data={items,page,size,totalElements}`. GET không thay đổi workflow hoặc ghi audit.

| Phần API-115 | Hành vi |
| --- | --- |
| Quyền đọc | Chỉ Staff; `STAFF + DOCUMENT_READ + WORKSPACE_VIEW` phải cùng workspace grant. Repository của candidate phải thuộc chính grant đó |
| Scope | Tenant/workspace/repository được áp tại backend trước query pagination/count. Filter scope ngoài quyền trả 403; không ghép quyền giữa các grant |
| Filter | AND giữa workspace, repository connection, template, drift severity và khoảng submission inclusive |
| Sort | REPOSITORY, TEMPLATE, DRIFT_SEVERITY, SUBMISSION_DATE; ASC/DESC; NULL cuối; `versionId ASC` phá hòa. Repository/template theo UUID; severity theo LOW < MEDIUM < HIGH < CRITICAL |
| Pagination/budget | Mặc định page 0, size 20, submission DESC; max size 100, statement timeout 2000ms cấu hình được. Đây là query budget, chưa phải load/SLA acceptance |
| Validation | Query sai kiểu/enum/ngày, khoảng ngày ngược, query lạ/lặp/rỗng hoặc vượt budget bị 400 Problem. Queue/page rỗng hợp lệ trả 200 |
| Metadata | Submission time/actor lấy receipt mới nhất; legacy thiếu receipt giữ NULL. Severity chưa biết giữ NULL, không suy ra LOW |
| HTTP | Success có `Cache-Control: no-store` và correlation header; lỗi S04 theo RFC 9457/stable code/correlationId |

## Auth và persistence

```text
JWT S01 → Gateway/S04 xác minh → S01 API-038 access context
  → S04 Staff read policy → tenant RLS + scoped query/count → DTO
```

`StaffReadAccessResolver` sử dụng `S01AccessContextClient` chung, không tin quyền do client tự khai báo.
API-038 chạy trước transaction S04. S01 dùng binding S02 để tính effective repository access;
queue không gọi trực tiếp S02, không xin Service JWT và không gọi fresh API-039 cho GET.

`ReviewQueueServiceImpl` giữ `@Transactional(readOnly=true, isolation=REPEATABLE_READ)` để
content/count cùng snapshot. Tenant context và statement timeout là transaction-local trên cùng connection.
View `document.staff_review_queue` dùng `security_invoker=true`, đọc các bảng S04 dưới RLS.
V5 bổ sung read model; không sửa migration đã áp dụng. Runtime đã validate V1–V9.

Các thành phần chính: `ReviewQueueController`, `ReviewQueueServiceImpl`, `ReviewQueueJpaRepository`,
`ReviewQueueEntry`, `ReviewQueueMapper`, query/response DTO, `ReviewQueueProperties` và exception handler.

## Phần bổ sung của nhánh

- Đồng bộ develop, giữ cấu hình queue trong Compose cùng các cấu hình mới từ develop.
- Sửa các khóa `livingdocs.authorization.*` bị trùng trong `PostgresTestSupport` sau auto-merge.
- Thêm [live runner](../../scripts/test_api115_live_flow.py),
  [collection live](../../tests/postman/liv144-review-queue-live.postman_collection.json) và
  [evidence JSON](LIV-144-test-evidence.json).
- Gắn nhãn harness/collection fixtures lịch sử, tránh dùng làm bằng chứng S01/S02 hiện tại.

Endpoint đã tồn tại trước đợt bổ sung này; phần mới hoàn thiện kiểm chứng tích hợp và bằng chứng API-115.

## Kiểm chứng API-115

| Kiểm tra | Kết quả và ranh giới |
| --- | --- |
| S04 `mvn -B -ntp verify` | **255 tests PASS**, 0 failure/error/skip, build JAR thành công 10:46:08 UTC+7; là toàn suite S04, không phải 255 test riêng queue |
| Suite queue | **13 tests PASS** trong lượt verify trên: 11 API integration + 2 service; dùng PostgreSQL thật và authority test riêng, không tính là tích hợp S01/S02 live |
| Live runner | **68 checks PASS**, gồm cả chuẩn bị dữ liệu và kiểm tra dependency; không phải 68 HTTP requests hay 68 test riêng endpoint |
| Newman queue | **10 GET requests / 40 assertions PASS**, không pending/failed; kiểm scoped queue, sort, page, empty result và query lỗi |
| Auth live | Staff hợp lệ đọc được; Developer, account không tenant, Staff không có effective repository access và filter ngoài quyền bị từ chối |
| Query live | 8 tổ hợp sort/direction đọc lặp ổn định; pagination/count, trang rỗng, filter không có kết quả và 12 query lỗi đạt assertion |
| Tính cập nhật của queue | Candidate đã Submit xuất hiện; khi workflow rời Staff Review thì biến mất; Submit lại xuất hiện theo receipt mới nhất |
| Read-only live | Version/receipt/decision/audit/content revision được đọc DB trước/sau nhóm GET và denied reads: không đổi |
| OpenAPI/Gateway static | 6 YAML specifications PASS; 128 catalogued APIs / 104 exact method+path / 26 route groups PASS, không expose internal; đây là kiểm tĩnh |

Live dùng JWT Login và quyền repository thật từ S01/S02. Document/Draft được tạo qua API,
không dùng SQL cấp quyền, đặt grant VERIFIED, tạo candidate hoặc gán severity. SQL chỉ đọc DB kiểm chứng.
Build queue được xác nhận bằng JAR/image hash trong evidence; S04 local giới hạn **0.5 CPU / 512 MiB**.

Trong kiểm tra queue sau thay đổi workflow, PASS được thực hiện qua runtime API-120 của nhánh khác;
LIV-144 chỉ xác nhận kết quả đọc queue và không nhận phần triển khai hoặc nghiệm thu API-120.

Chạy lại bằng private environment đã có quyền và dữ liệu nền hợp lệ:

```powershell
python scripts/test_api115_live_flow.py --environment <PRIVATE.environment.json> --ca-file <trusted-ca.crt> --output backend/document-governance-service/target/liv144-live.json --newman
```

Runner tạo dữ liệu riêng qua API; credentials, backup và private environment ở ngoài Git.
Chi tiết resource IDs, helper/dependency calls và baseline runtime được giữ trong evidence để truy vết,
không được tính thành phạm vi triển khai API-115.

## Giới hạn và điều kiện nghiệm thu

| Phần | Tác động đối với queue |
| --- | --- |
| Severity S03 | Chưa có giao tiếp thật và mapping được xác minh để cập nhật severity đúng candidate/source. Queue giữ NULL; lọc/sort severity có giá trị mới có component coverage. Không chặn đọc candidate thủ công đã Submit |
| Template metadata | Lọc template không tồn tại đã test live; filter/sort trên template có giá trị được kiểm bằng component, chưa có live dataset tương ứng |
| Repository-free | Logic đọc theo workspace có trong S04; chưa kiểm chứng live DOCUMENT_READ từ S01 khi workspace không có effective repository grant |
| Gateway JWT error | Gateway chặn thiếu/sai JWT bằng 401 nhưng thiếu Problem body; direct S04 đúng. Đây là finding Gateway, không tuyên bố toàn tuyến error envelope PASS |
| Failure/security coverage | Tenant isolation/pool reuse, DB timeout/recovery và malformed/unavailable authority có component coverage. Chưa chạy live grant revoke/dependency outage hoặc đầy đủ cross-tenant dataset trong đợt này |
| Nghiệm thu | Chưa xác nhận FE integration, load/SLA, Owner contract acceptance hoặc remote CI trên commit bàn giao. Vai trò đọc ngoài Staff cần quyết định riêng |

S03 đã có engine/persistence severity ở commit `e0162d1` của nhánh phân tích, nhưng README mục M6.3
vẫn ghi adapters/read controllers chờ tích hợp. Candidate schema `DriftIssueView.severity` không tự trở thành
API hoặc nguồn dữ liệu runtime. Khi nối sau cần thống nhất version/source mapping và xử lý nhiều issue;
không tự chọn mức cao nhất hoặc đọc chéo schema S03.

Backend có bằng chứng để review trong phạm vi Staff Queue. PR Ready/merge/Jira Done vẫn theo Gitflow,
required CI và review/acceptance tương ứng; không suy ra toàn Flow 1 đã hoàn tất.

## Nguồn và mức xác thực

| Nguồn | Tác giả, phiên bản, nơi đăng và thời gian | Mức xác thực |
| --- | --- | --- |
| [LIV-144](https://huutiense25.atlassian.net/browse/LIV-144) | Jira; HAI NGUYEN XUAN; updated 23/11/2026 14:48:53 UTC+7 | Đọc lại 04/12; scope/AC In Progress, không thay runtime evidence |
| [LD-API-001](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/11337744) | Owner TIỀN HUỲNH PHẠM HỮU; Confluence historical v2, 24/10/2026 14:57:37 UTC | Đã đọc đúng version và xác minh authorId; API-115/STAFF_SCOPE; vẫn là contract candidate |
| [REQ-07 SRS](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/3702801) | Cùng Owner; Confluence historical v3, 19/10/2026 19:10:36 UTC | Đối chiếu FR-REV-001/002, xác minh metadata; không dùng bản thành viên khác publish thay bản Owner |
| [REQ-02 RBAC](https://huutiense25.atlassian.net/wiki/spaces/LPKB/pages/3670017) | Cùng Owner; Confluence v6, 19/10/2026 18:05:36 UTC | Đọc lại 04/12; requirement-level permissions, chưa tự mở quyền ngoài Staff |
| [Master Decision](../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md) | Snapshot repo 13/11/2026; Project Owner/Leader | Đối chiếu LD-D02–06, D10–12, D17; giữ nguyên blob `938096139242e80ea5ec3147ab0434fda3bce538` |
| [Gitflow](../gitflow.md), [Flow 1](flow1/README.md), source/OpenAPI/migrations | Repository; các baseline/hash trong evidence | Xác định task/API và implementation; tài liệu tổng hợp không thay kiểm thử runtime |
| [S03 README](https://github.com/huutienSE/LivingDocs/blob/e0162d1b5cd381cecc5f315b4a6f822c2fcc44f1/backend/source-intelligence-service/README.md#L110) | Git commit `e0162d1`, `nhanhehehe`, 26/11/2026 19:30:08 UTC+7 | Implementation dependency đã đọc; không coi README hoặc interface là contract do Owner phê duyệt |

Nguồn Owner được kiểm tra metadata/nội dung qua Atlassian; các candidate chưa tự thành field-level approval.
Evidence local và hash cho phép truy vết kết quả; chưa thay QA hoặc quyết định nghiệm thu của Owner.
