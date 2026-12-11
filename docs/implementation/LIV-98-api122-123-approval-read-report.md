# LIV-98 — API-122 Approval Queue và API-123 Approval Context (Manager, S04)

**Người làm:** Thịnh (thinh vo), có AI hỗ trợ. **Cập nhật:** 04/12/2026, UTC+7.
**Nhánh:** `feature/LIV-98-s04-approval-queue-context`, đã gộp `develop` @ `9b92ca0` (sau PR #45 Staff Review, #48 Developer Document, #49 Staff queue).
**Jira:** [LIV-165](https://huutiense25.atlassian.net/browse/LIV-165) (API-122), [LIV-166](https://huutiense25.atlassian.net/browse/LIV-166) (API-123), sub-task của story LIV-98.
**Trạng thái:** kiểm thử local trên `develop` mới (Maven, stack thật S01 + S02 + Gateway + S04, Newman). Chưa có PR, remote CI hay reviewer độc lập.

## 1. Phạm vi

| API | Method + path | Mục đích |
|---|---|---|
| API-122 | `GET /api/v1/approval-queue?page&size` | Danh sách version đang chờ Manager duyệt, trong phạm vi Manager có quyền |
| API-123 | `GET /api/v1/document-versions/{versionId}/approval-context` | Toàn bộ ngữ cảnh để Manager quyết định một version: nội dung hiện tại, source binding, quyết định của Staff, các vòng Manager trước, evidence |

Cả hai là **read-only**: không đổi state, không ghi decision, không ghi audit. Quyết định duyệt (API-124) nằm ngoài phạm vi. API-124 sẽ dùng API-123 làm nguồn dữ liệu hiển thị, còn If-Match của nó dùng ETag mà API-123 trả về.

## 2. Nghiệp vụ mô tả bằng lời

1. Một tài liệu đi qua flow1: Developer submit (API-119) → Staff review → Staff **PASS** (API-120) → version chuyển sang `state=IN_REVIEW, review_stage=MANAGER_APPROVAL`. Từ thời điểm này version nằm trong **hàng chờ của Manager**.
2. Manager mở màn hình hàng chờ (API-122) và chỉ thấy các version:
   - thuộc **tenant của mình** (RLS PostgreSQL chặn ở tầng DB);
   - thuộc **workspace** mà Manager có role `MANAGER` và permission `DOCUMENT_FINAL_APPROVE`;
   - và **repository** của tài liệu nằm trong danh sách repository đã VERIFIED của chính workspace đó. Tài liệu không gắn repository vẫn hiển thị nếu workspace đúng.
   - Quyền **không được cộng dồn giữa các workspace**: repo X được cấp ở workspace B không mở tài liệu repo X ở workspace A.
3. Thứ tự hàng chờ: version **Staff PASS sớm nhất lên đầu** (FIFO, công bằng cho người submit). Version cùng thời điểm thì xếp theo thời gian tạo, cuối cùng theo id để thứ tự ổn định giữa các trang.
4. Manager bấm vào một dòng → API-123 trả đầy đủ ngữ cảnh. Cờ `awaitingManagerDecision=true` chỉ khi version đang ở đúng `IN_REVIEW/MANAGER_APPROVAL`. Version ở giai đoạn khác (Staff review, Draft, Approved…) vẫn đọc được (200) nhưng cờ là `false`, để UI biết không hiển thị nút Approve/Return.
5. Quyền được lấy **mới mỗi request** từ S01 (API-038), không cache. Manager bị thu hồi role thì request kế tiếp bị 403 ngay, dù JWT cũ vẫn còn hạn.
   - Từ LIV-162, S01 hỏi S02 binding của từng repository grant. Nếu S02 không xác nhận repository nào, S01 ẩn mọi quyền `DOCUMENT_*`, nên Manager chỉ có role `MANAGER` mà không có repository hợp lệ cũng bị 403.
   - Khi S02 kích hoạt lại binding, revision tăng; S01 chỉ trả quyền lại sau khi grant được xác minh lại với revision mới.
6. Khi S01 không trả lời, hệ thống **fail closed** với 503 `AUTHORIZATION_UNAVAILABLE` và không trả dữ liệu.
7. Version thuộc tenant khác trả **404** (không lộ chuyện nó tồn tại). Version cùng tenant nhưng ngoài workspace/repository được cấp trả **403** `APPROVAL_FORBIDDEN`.

## 3. High level design

```mermaid
flowchart LR
  UI[Web UI Manager] -->|Bearer JWT| GW[Gateway<br/>Spring Cloud Gateway]
  GW -->|route API-122/123| C
  subgraph S04[S04 Document Governance]
    C[ApprovalQueryController] --> S[DocumentApprovalQueryService<br/>impl: DocumentApprovalQueryServiceImpl]
    S --> A[S01ApprovalAuthorizationClient]
    S --> SC[ApprovalScope<br/>tenant/workspace/repo rule]
    S --> R[ApprovalQueryRepository<br/>native SQL + RLS]
    C --> M[ApprovalQueryMapper<br/>MapStruct]
  end
  A -->|API-038 access-context| S01[S01 Identity]
  R -->|set_config app.tenant_id| DB[(PostgreSQL<br/>schema document, RLS)]
```

| Tầng | Lớp | Trách nhiệm |
|---|---|---|
| Controller | `ApprovalQueryController` | Validate `page`/`size`, giới hạn `max-page-size`, header `Cache-Control: no-store`, `ETag` cho API-123, bọc `SuccessResponse.of(SuccessCode, data)` |
| Service | `DocumentApprovalQueryService` + `impl` | Rule nghiệp vụ: dựng scope trước mọi truy vấn DB, đặt tenant RLS, phân trang, 404 trước 403, tính `awaitingManagerDecision`. `@Transactional(readOnly = true)` |
| Domain model | `ApprovalScope`, `ApprovalQueueItem`, `ApprovalQueuePage`, `ApprovalContext` | Record bất biến, `ApprovalScope.covers/require` là luật phân quyền duy nhất |
| Client | `S01ApprovalAuthorizationClient` | Dùng lại `S01AccessContextClient` (API-038) có sẵn, lọc grant `MANAGER` + `DOCUMENT_FINAL_APPROVE`, map lỗi S01 sang exception có kiểu |
| Repository | `ApprovalQueryRepository` | Native SQL read-only trong transaction `MANDATORY`. `set_config('app.tenant_id', …, true)` |
| DTO / Mapper | `ApprovalQueueResponse`, `ApprovalContextResponse`, `ApprovalQueryMapper` | Hợp đồng JSON tách khỏi model. MapStruct `unmappedTargetPolicy=ERROR`. Phần `version` dùng lại `ReviewResponse` (DocumentVersionView) của LIV-118 |
| Error | `InsufficientApprovalScopeException`, `ApprovalAuthorizationUnavailableException`, `ReviewErrorCode.APPROVAL_FORBIDDEN` | RFC 9457 `application/problem+json` có `code` và `correlationId` qua handler sẵn có |

Thiết kế dùng lại hạ tầng của LIV-118/LIV-143 (JWT resource server, `S01AccessContextClient`, problem handler, `VersionEtags`, RLS) nên không có code mock hay nhánh "tạm" trong runtime. Mock chỉ nằm trong test.

## 4. Sequence các luồng chính

### 4.1 API-122 — Hàng chờ

```mermaid
sequenceDiagram
  autonumber
  actor M as Manager
  participant GW as Gateway
  participant C as ApprovalQueryController
  participant S as QueryServiceImpl
  participant A as S01ApprovalAuthorizationClient
  participant S01 as S01 API-038
  participant R as ApprovalQueryRepository
  participant DB as PostgreSQL (RLS)
  M->>GW: GET /api/v1/approval-queue?page=0&size=20 (Bearer)
  GW->>C: forward
  C->>C: validate page>=0, 1<=size<=max (else 400)
  C->>A: resolve(jwt)
  A->>S01: GET access-context
  alt S01 401 / 403 / lỗi
    S01-->>A: error
    A-->>C: 401 / 403 APPROVAL_FORBIDDEN / 503 AUTHORIZATION_UNAVAILABLE
  end
  S01-->>A: tenant + workspaceGrants
  A-->>C: ActorContext (chỉ grant MANAGER + FINAL_APPROVE)
  C->>S: queue(actor, page, size)
  S->>S: ApprovalScope.of(actor) (không grant → 403, chưa chạm DB)
  S->>R: setTenant(tenant)
  R->>DB: set_config('app.tenant_id')
  S->>R: countQueue(scope)
  alt page nằm ngoài tổng
    S-->>C: page rỗng + total
  else
    S->>R: findQueue(scope, offset, size) ORDER BY staff_passed_at, created_at, id
  end
  S-->>C: ApprovalQueuePage
  C-->>M: 200 {code, message, data:{items,page,size,totalElements,totalPages}}, no-store
```

### 4.2 API-123 — Approval context

```mermaid
sequenceDiagram
  autonumber
  actor M as Manager
  participant C as ApprovalQueryController
  participant S as QueryServiceImpl
  participant A as S01ApprovalAuthorizationClient
  participant R as ApprovalQueryRepository
  M->>C: GET /document-versions/{id}/approval-context
  C->>A: resolve(jwt) (cùng luồng lỗi 401/403/503 như 4.1)
  C->>S: context(id, actor)
  S->>S: ApprovalScope.of(actor)
  S->>R: setTenant + findHeader(tenant, id)
  alt không có trong tenant (RLS)
    S-->>C: 404 DOCUMENT_VERSION_NOT_FOUND
  end
  S->>S: scope.require(tenant, workspace, repo) (ngoài scope → 403, không đọc chi tiết)
  S->>R: findCurrentContent, findStaffDecisions, findApprovalDecisions, findEvidence
  S->>S: awaiting = IN_REVIEW && MANAGER_APPROVAL
  S-->>C: ApprovalContext
  C-->>M: 200 + ETag "<versionId>:revision-<n>", no-store
```

## 5. Ma trận status

| Status | Khi nào | API-122 | API-123 |
|---|---|---|---|
| 200 | Thành công (queue rỗng vẫn 200) | ✓ | ✓ (kèm ETag) |
| 400 `INVALID_REQUEST` | `page<0`, `size<1`, `size>max`, versionId không phải UUID | ✓ | ✓ |
| 401 | Thiếu hoặc sai JWT, S01 báo unauthenticated (có `WWW-Authenticate`) | ✓ | ✓ |
| 403 `APPROVAL_FORBIDDEN` | Không có grant Manager, hoặc version ngoài workspace/repo được cấp | ✓ | ✓ |
| 404 `DOCUMENT_VERSION_NOT_FOUND` | Version không tồn tại trong tenant | – | ✓ |
| 406 | `Accept` không hỗ trợ | ✓ | ✓ |
| 500 | Lỗi không lường trước (problem+json, không lộ stack) | ✓ | ✓ |
| 503 `AUTHORIZATION_UNAVAILABLE` | S01 không truy cập được: fail closed | ✓ | ✓ |

OpenAPI đã cập nhật đầy đủ input, output và status trong `contracts/openapi/s04-document.yaml` (operationId `getApprovalQueue`, `getApprovalContext`, `x-contract-state: IN_PROGRESS`). Schema mới: `ApprovalQueueView`, `ApprovalQueueItem`, `ApprovalContextView`, `ApprovalContent`, `ApprovalStaffDecision`, `ApprovalManagerDecision`, `ApprovalEvidence`. Test runtime so sánh springdoc `/v3/api-docs` với file YAML tĩnh. Theo tiền lệ API-113, mỗi method + path chỉ được mô tả ở một spec nên contract đặt trong `s04-document.yaml`. `s04-document-review.yaml` chỉ thêm `APPROVAL_FORBIDDEN` vào enum Problem.

## 6. Kiểm thử và bằng chứng (04/12/2026, trên `develop` @ `9b92ca0`)

| Mức | Nội dung | Kết quả |
|---|---|---|
| Unit: `ApprovalScopeTest` | Phân lớp tương đương tenant/workspace/repo, không cộng dồn grant, repo null | 7/7 |
| Unit: `S01ApprovalAuthorizationClientTest` | Lọc grant Manager, MANAGER không có `DOCUMENT_*` (S01 ẩn khi không có repo hợp lệ), user không tenant, map lỗi S01 → 401/403/503 | 5/5 |
| Unit: `DocumentApprovalQueryServiceImplTest` | 403 trước DB, phân trang, trang đúng biên `page*size == total`, trang cuối thiếu, trang vượt tổng, 404 trước 403, 403 không đọc chi tiết, tài liệu không gắn repo, cờ awaiting | 10/10 |
| Unit: `ApprovalQueuePageTest` | BVA `totalPages` (0, 1, đúng bội số, dư 1…), danh sách bất biến | 8/8 |
| Unit: `ApprovalQueryMapperTest` | Map đủ field queue/context, queue rỗng, giá trị null giữ null | 4/4 |
| Integration: `ApprovalQueryApiIntegrationTest` | PostgreSQL thật, JWT thật, S01 stub HTTP. Scope/thứ tự, BVA page/size, queue rỗng, 401/403/503, ETag, stage khác, 404/400, Manager 2 workspace không trộn grant, tài liệu không gắn repo, S01 ẩn `DOCUMENT_*` → 403, 406, DB không đổi, parity OpenAPI runtime/tĩnh | 13/13 |
| Regression toàn S04 (`mvn verify`) | Toàn bộ test S04 trên `develop` mới + test LIV-98 | **302/302 PASS** |
| Stack thật cục bộ: `scripts/test_api122_123_integration.py` | S01 + **S02** + Gateway + S04 jar thật, PostgreSQL/Redis tạm. Đăng ký/đăng nhập thật, API-038 thật với S01 → S02 binding verify thật, RLS cross-tenant, thu hồi/khôi phục role cùng JWT, S02 báo binding inactive → 403, kích hoạt lại cần xác minh lại grant, tắt S01 → 503, snapshot DB không đổi | **21/21 PASS** |
| Newman qua Gateway: `liv98-approval-read.postman_collection.json` | 4 phase: Manager reads / Revoked Manager / S01 unavailable / S02 binding inactive | **32 requests, 37 assertions, 0 fail** |
| Newman live: `liv98-approval-live.postman_collection.json` | Bộ đọc dùng cho môi trường thật; ở đây chạy trên dữ liệu của runner cục bộ để kiểm cú pháp và kỳ vọng | **11 requests, 22 assertions, 0 fail** |
| Static: `scripts/validate_gateway_openapi.py` | Inventory và route | PASS (128 API) |

Bằng chứng lưu tại [LIV-98-test-evidence.json](LIV-98-test-evidence.json). File không chứa password hay token.

### Cách chạy

```powershell
# Working directory: repository root. Cần Java 21, Python 3, Node, Docker (hoặc PostgreSQL/Redis local)
cd backend/identity-organization-service; mvn -B -ntp -DskipTests package; cd ../..
cd backend/repository-integration-service; mvn -B -ntp -DskipTests package; cd ../..
cd infrastructure/api-gateway; mvn -B -ntp -DskipTests package; cd ../..
cd backend/document-governance-service; mvn -B -ntp verify; cd ../..
npm.cmd install --prefix "$env:TEMP/livingdocs-newman" newman@6.2.3 --no-audit --no-fund
python -X utf8 scripts/test_api122_123_integration.py --newman --newman-cli "$env:TEMP/livingdocs-newman/node_modules/newman/bin/newman.js"
# Không có Docker: thêm --local-pg-bin <thư mục bin PostgreSQL 16> --local-redis <redis-server>
```

Runner cục bộ tự dựng DB tạm, đọc số migration/RLS mong đợi từ `backend-ci.yaml`, seed fixture, đổi trạng thái giữa các phase (thu hồi role, S02 binding inactive, tắt S01) rồi dọn sạch. Không dùng `.env` hay DB ứng dụng.

**Luồng thật (không SQL), theo chuẩn LIV-144**, chạy trên môi trường đã có tài khoản Manager/Staff/Developer, repository GitHub đã bind và grant đã xác minh:

```powershell
python -X utf8 scripts/test_api122_123_live_flow.py --environment <PRIVATE.environment.json> --ca-file <trusted-ca.crt> --newman
```

Runner live tạo 3 tài liệu qua API-100/105, Submit cả 3, Staff PASS 2 (API-120, có thể chỉ định `passDecisionBase`), rồi kiểm API-122/123: thứ tự hàng chờ, version còn ở Staff Review không lọt vào, ETag theo revision thật, phân trang, query lỗi, Staff/Developer bị 403, anonymous/JWT sai bị 401 ở S04 và Gateway, đọc không làm đổi DB (nếu cho `postgresContainer`). Biến bắt buộc: `s01Base`, `gatewayUrl`, `directS04Url`, `managerEmail/Password`, `staffEmail/Password`, `developerEmail/Password`, `tenantId`, `workspaceId`, `repositoryConnectionId`, `collectionId`, `targetRef`. **Chưa chạy** trong đợt này vì cần tài khoản và GitHub thật.

## 7. Quyết định đã chọn (cần anh Tiền xác nhận)

| # | Vấn đề | Đã chọn | Lý do |
|---|---|---|---|
| 1 | Base branch | Ban đầu tách từ LIV-118; nay đã gộp `develop` mới (LIV-143..149, LIV-164) | Phần nền Staff Review đã vào `develop` qua PR #45, PR mở thẳng vào `develop` được |
| 2 | No Self Final Approval | API đọc **không** chặn và **không** gắn cờ self-approval | Rule này thuộc API-124/LIV-120 (thời điểm ghi quyết định). Nếu UI cần ẩn nút thì có thể thêm field sau |
| 3 | Version không ở MANAGER_APPROVAL | API-123 vẫn 200, `awaitingManagerDecision=false` | Manager xem lại lịch sử được, UI dựa vào cờ để ẩn nút |
| 4 | Kích thước trang | Mặc định 20, tối đa 100 (`S04_APPROVAL_QUEUE_MAX_PAGE_SIZE`) | Chặn truy vấn quá lớn |
| 5 | Thứ tự hàng chờ | Staff PASS sớm nhất trước | FIFO |
| 6 | Version contract | Giữ `0.2.0`, state `IN_PROGRESS` | Chưa biết quy ước bump của nhóm |

## 8. Giới hạn và phụ thuộc

| Hạng mục | Trạng thái |
|---|---|
| Version ở MANAGER_APPROVAL trong runner cục bộ | **Controlled SQL fixture**, ghi rõ trong evidence. Luồng thật (Submit + Staff PASS) có trong `test_api122_123_live_flow.py`, cần môi trường có GitHub thật |
| Repository grant + S02 binding trong runner cục bộ | Fixture SQL dạng đã xác minh bởi S02; S01 gọi S02 verify thật nhưng không có GitHub App / quy trình Request-Verify-Activate |
| Gateway 401 | Gateway chặn đúng nhưng body không theo RFC 9457 (cùng finding với LIV-144); runner live ghi vào `externalFindings` |
| API-124 (quyết định Manager) | Ngoài phạm vi (Bảo, LIV-171), dùng ETag và dữ liệu của API-123 |
| Remote CI / review / deploy | Chưa có |

## 9. Đối chiếu Master Decision

| Quy tắc | Bằng chứng |
|---|---|
| Layered architecture, Service interface + Impl, constructor injection | Mục 3 |
| JPA/Hibernate, Flyway, RLS | Không thêm migration. Truy vấn native read-only trong transaction `MANDATORY` với tenant RLS. `ddl-auto=validate` giữ nguyên |
| API contract | Success envelope `SuccessResponse`, RFC 9457, OpenAPI tĩnh = runtime (test parity) |
| Test criteria | Unit (happy/bad), integration DB thật, real stack, Newman qua Gateway |
| Gitflow | Không merge `develop`/`main`, không merge PR cũ chưa review |

## 10. File thay đổi

**Mới (S04 main):**
- `client/S01ApprovalAuthorizationClient`
- `controller/ApprovalQueryController`
- `dto/response/ApprovalQueueResponse`, `dto/response/ApprovalContextResponse`
- `exception/InsufficientApprovalScopeException`, `exception/ApprovalAuthorizationUnavailableException`
- `mapper/ApprovalQueryMapper`
- `model/ApprovalScope`, `model/ApprovalQueueItem`, `model/ApprovalQueuePage`, `model/ApprovalContext`
- `repository/ApprovalQueryRepository`
- `service/DocumentApprovalQueryService`, `service/impl/DocumentApprovalQueryServiceImpl`

**Sửa:**
- `ReviewErrorCode`, `SuccessCode`, `ReviewProblem`, `ReviewSecurityConfiguration`, `application.yaml`
- `ReviewApiIntegrationTest`: thêm 2 path vào danh sách runtime path

**Test:**
- `approval/ApprovalScopeTest`, `approval/S01ApprovalAuthorizationClientTest`, `approval/DocumentApprovalQueryServiceImplTest`
- `approval/ApprovalQueuePageTest`, `approval/ApprovalQueryMapperTest`
- `ApprovalQueryApiIntegrationTest`

**Contract / tooling:**
- `contracts/openapi/s04-document.yaml`, `s04-document-review.yaml`, `sprint3-route-inventory.json`
- `tests/postman/liv98-approval-read.postman_collection.json` (runner cục bộ), `tests/postman/liv98-approval-live.postman_collection.json` (môi trường thật)
- `scripts/test_api122_123_integration.py` (stack thật cục bộ, có S02), `scripts/test_api122_123_live_flow.py` (luồng thật, không SQL)
- Report này và `LIV-98-test-evidence.json`
