# LIV-180 — Báo cáo triển khai & nghiệm thu S04 API-124 (Manager Final Approval) & API-125 (Approval History)

- **Jira:** `LIV-180` (*S3-US02-T05 — S04 API-124 / API-125 Manager Final Approval & Approval History*, Story cha `LIV-98`)
- **Service:** `backend/document-governance-service` (**S04 Document Governance**, Java 21 / Spring Boot 4.1.1 / PostgreSQL + Flyway + RLS)
- **Nhánh làm việc:** `feature/LIV-180-s04-manager-approval-history` (tách từ `develop` @ `c3801f8`, **chỉ commit local, chưa push**)
- **Ngày hoàn tất kiểm chứng local:** 2026-12-05 (UTC+7)

---

## 1. Phạm vi & Files/Symbols chính

### 1.1 Phạm vi API đã triển khai
1. **API-124 (`api124_post`):** `POST /api/v1/document-versions/{versionId}/manager-decisions` — xử lý 4 quyết định `FINAL_APPROVE`, `RETURN_TO_STAFF`, `RETURN_TO_DEVELOPER`, `REJECT` với S01 fresh authorization (`API-039`), No Self Final Approval, S02 source freshness guard (`API-070` chỉ cho `FINAL_APPROVE`), `If-Match` / `ETag`, `Idempotency-Key` replay/conflict và atomic PostgreSQL audit.
2. **API-125 (`api125_get`):** `GET /api/v1/document-versions/{versionId}/approval-history?page&size` — truy vấn chỉ đọc (`REPEATABLE_READ`) danh sách quyết định Manager theo `DOCUMENT_SCOPE` (`DOCUMENT_READ` + `WORKSPACE_VIEW` qua S01 `API-038`), phân trang xác định theo `round_no ASC, decided_at ASC, approval_decision_id ASC`.

### 1.2 Files & Symbols chính
- **Flyway Migration (`V10`):**
  - [V10__manager_approval_idempotency_and_snapshot.sql](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/resources/db/migration/V10__manager_approval_idempotency_and_snapshot.sql) — bổ sung `idempotency_key`, `expected_revision`, `resulting_revision`, `resulting_state`, `resulting_stage`, `evidence_refs`, `response_snapshot`, constraints `ck_approval_decisions_evidence`, `ck_approval_response_snapshot`, `ck_approval_decisions_result`, `uq_approval_decisions_request`, `uq_approval_decisions_revision` và index `ix_approval_decisions_history` trên `document.approval_decisions`.
- **Domain Model, Policy, Entity & Config:**
  - [ManagerDecisionAction.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/model/ManagerDecisionAction.java), [ManagerDecision.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/model/ManagerDecision.java), [ManagerDecisionCommand.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/model/ManagerDecisionCommand.java), [ManagerDecisionResult.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/model/ManagerDecisionResult.java), [ManagerApprovalAudit.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/model/ManagerApprovalAudit.java)
  - [DocumentVersion.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/model/DocumentVersion.java) (`decided(ManagerDecisionAction)`, `creatorActorRef`, `initiatedByIdentityId`, `sourceComparisonSha`, `sourceCapturedAt`; giữ nguyên 2 constructor cũ)
  - [ManagerDecisionPolicy.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/model/ManagerDecisionPolicy.java), [SuccessCode.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/model/SuccessCode.java) (`MANAGER_DECISION_RECORDED`, `APPROVAL_HISTORY_LOADED`)
  - [ApprovalDecisionEntity.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/entity/ApprovalDecisionEntity.java) (`@Immutable`, `Persistable<UUID>`)
  - [ApprovalHistoryProperties.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/config/ApprovalHistoryProperties.java), [application.yaml](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/resources/application.yaml)
- **Security, S01 Client & Exceptions:**
  - [S01FreshAuthorizationClient.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/client/S01FreshAuthorizationClient.java) (bổ sung `"DOCUMENT_FINAL_APPROVE"` vào allowlist)
  - [S01FreshApprovalAuthorizationClient.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/client/S01FreshApprovalAuthorizationClient.java)
  - [ManagerEligibilityGuard.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/security/ManagerEligibilityGuard.java)
  - [ManagerDecisionException.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/exception/ManagerDecisionException.java), [ApprovalHistoryExceptionHandler.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/exception/ApprovalHistoryExceptionHandler.java), [ReviewProblem.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/dto/response/ReviewProblem.java)
- **Repositories, Mappers, Services & Controllers:**
  - [ApprovalDecisionJpaRepository.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/repository/ApprovalDecisionJpaRepository.java), [ApprovalDecisionRepository.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/repository/ApprovalDecisionRepository.java), [DocumentVersionRepository.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/repository/DocumentVersionRepository.java) (`updateManagerDecision`), [DocumentAuditRepository.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/repository/DocumentAuditRepository.java) (`insert(ManagerApprovalAudit)`)
  - [ApprovalPersistenceMapper.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/mapper/ApprovalPersistenceMapper.java), [ManagerDecisionMapper.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/mapper/ManagerDecisionMapper.java), [JacksonApprovalSnapshotCodec.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/mapper/JacksonApprovalSnapshotCodec.java), [ApprovalHistoryMapper.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/mapper/ApprovalHistoryMapper.java)
  - [DocumentApprovalDecisionService.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/service/DocumentApprovalDecisionService.java), [DocumentApprovalDecisionServiceImpl.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/service/impl/DocumentApprovalDecisionServiceImpl.java)
  - [ApprovalHistoryService.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/service/ApprovalHistoryService.java), [ApprovalHistoryServiceImpl.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/service/impl/ApprovalHistoryServiceImpl.java)
  - [ManagerDecisionController.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/controller/ManagerDecisionController.java), [ApprovalHistoryController.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/controller/ApprovalHistoryController.java)
  - DTOs: [ManagerDecisionRequest.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/dto/request/ManagerDecisionRequest.java), [ApprovalHistoryQuery.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/dto/request/ApprovalHistoryQuery.java), [ApprovalHistoryView.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/dto/response/ApprovalHistoryView.java), [ApprovalHistoryItemView.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/dto/response/ApprovalHistoryItemView.java)
- **Contracts, Postman & Tests:**
  - [s04-document.yaml](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/contracts/openapi/s04-document.yaml), [s04-document-review.yaml](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/contracts/openapi/s04-document-review.yaml), [sprint3-route-inventory.json](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/contracts/openapi/sprint3-route-inventory.json)
  - [liv180-manager-approval-history.postman_collection.json](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/tests/postman/liv180-manager-approval-history.postman_collection.json)
  - Tests mới: `ApprovalMigrationIntegrationTest`, `S01FreshApprovalAuthorizationClientTest`, `ManagerEligibilityGuardTest`, `ManagerDecisionPolicyTest`, `ApprovalHistoryMapperTest`, `ManagerDecisionApiIntegrationTest`, `ManagerDecisionConcurrencyIdempotencyIntegrationTest`, `ApprovalHistoryApiIntegrationTest`, `ManagerDecisionRestartIntegrationTest`, `ApprovalHistoryRestartIntegrationTest` (+ cập nhật `ReviewMigrationIntegrationTest` và `ReviewApiIntegrationTest`).

### 1.3 Danh sách Commit Local (`develop..HEAD`)
| Thứ tự | Hash | Loại | Commit Message |
|---|---|---|---|
| 1 | `2bc47a2` | Migration | `feat(s04): add V10 migration for manager approval idempotency, snapshot and history index` |
| 2 | `3ccc2f6` | Contracts/DTO | `chore(s04): define type contracts, entities and service interfaces for LIV-180` |
| 3 | `c8f5fe5` | Test (T1) | `test(s04): add V10 migration, constraints and RLS append-only integration tests` |
| 4 | `9a603fa` | Test (T2) | `test(s04): add unit tests for S01 fresh approval auth, no-self-approval guard and decision policy` |
| 5 | `0358e9e` | Test (T3) | `test(s04): add API-124 integration tests for transitions, authz, self-approval and S02 guard` |
| 6 | `ba952c5` | Test (T4) | `test(s04): add API-124 If-Match concurrency, race and idempotency replay integration tests` |
| 7 | `f9dae66` | Test (T5) | `test(s04): add API-125 approval history read-only, DOCUMENT_SCOPE and pagination integration tests` |
| 8 | `6a2f706` | Test (T6) | `test(s04): add restart persistence integration tests for API-124 and API-125` |
| 9 | `41a7660` | Slice 1 `(S)` | `(S) feat(s04): implement API-124 FINAL_APPROVE flow with S01 fresh auth, no-self-approval and S02 source guard` |
| 10 | `181218f` | Slice 2 `(S)` | `(S) feat(s04): implement API-124 return and reject transitions with validation guards` |
| 11 | `a5989d7` | Slice 3 `(S)` | `(S) feat(s04): implement API-124 If-Match concurrency and idempotency replay safety` |
| 12 | `799c822` | Slice 4 `(S)` | `(S) feat(s04): implement API-125 approval history read-only query and pagination` |
| 13 | `73259a6` | Config | `chore(s04): configure springdoc paths and approval history properties` |
| 14 | `722b5b2` | OpenAPI | `docs(openapi): update s04-document.yaml and s04-document-review.yaml for API-124 and API-125` |
| 15 | `9af9052` | Inventory | `docs(openapi): mark API-124 and API-125 IN_PROGRESS in sprint3-route-inventory.json` |
| 16 | `fce16dc` | Postman | `test(postman): add LIV-180 manager approval and history Newman collection` |
| 17 | `11f1ccc` | Test compile fix | `test(s04): fix ObjectAssert scalar count assertion in concurrency test` |
| 18 | `8a327d5` | Production fix | `fix(s04): align API-125 OpenAPI parameters with API-121 contract` |
| 19 | `919f785` | Test fixture/pool fix | `test(s04): update V10 migration count, absent-version ETag fixture and Hikari pool bounds` |

---

## 2. Quy ước & Invariants đã khóa

### 2.1 Quyết định kiến trúc D1–D5
| Mã | Quy ước khóa | Hiện thực trong code |
|---|---|---|
| **D1** | Wire & DB enum `decision`: `FINAL_APPROVE`, `RETURN_TO_STAFF`, `RETURN_TO_DEVELOPER`, `REJECT` | `ManagerDecisionAction` + `V10` `ck_approval_decisions_result` + `s04-document.yaml` |
| **D2** | Chỉ gọi `SourceReviewGuard.requireCurrent()` (`S02 API-070`) khi `decision == FINAL_APPROVE` (và có repo); `RETURN_*` / `REJECT` bỏ qua S02 | `DocumentApprovalDecisionServiceImpl` kiểm tra `command.decision() == ManagerDecisionAction.FINAL_APPROVE` trước Phase 4; stale SHA → `409 SOURCE_CHANGED_REVALIDATION_REQUIRED`, S02 lỗi → `503 SOURCE_VALIDATION_UNAVAILABLE` |
| **D3** | Tài liệu `repositoryConnectionId == null` trên API-124 **fail-closed** theo S01 PR2 `API-039` | `S01FreshAuthorizationClient.requireAllowed(..., "DOCUMENT_FINAL_APPROVE")` từ chối `repositoryConnectionId == null` → `503 AUTHORIZATION_UNAVAILABLE` (không hạ xuống `API-038`) |
| **D4** | API-125 dùng `DOCUMENT_SCOPE` (`DOCUMENT_READ` + `WORKSPACE_VIEW` qua S01 `API-038`); ngoài scope/khác tenant trả `404`; sort `round_no ASC, decided_at ASC, approval_decision_id ASC`; `Cache-Control: no-store`, không `ETag` | `ApprovalHistoryServiceImpl` (`@Transactional(readOnly = true, isolation = REPEATABLE_READ)`) + `DocumentReadPolicy` + `ApprovalHistoryController` |
| **D5** | Defer Outbox `CandidateLifecycleOutcome` sang Flow 2 | Chỉ commit atomic cục bộ `document_versions` + `approval_decisions` + `document_audits` trong 1 transaction PostgreSQL |

### 2.2 Invariants vận hành & Ma trận lỗi
- **No Self Final Approval (`403 SELF_APPROVAL_FORBIDDEN`):** `ManagerEligibilityGuard` chặn `FINAL_APPROVE` nếu `actor.identityId` khớp `initiated_by_identity_id`, `creator_actor_ref` (UUID case-insensitive/trim), hoặc bất kỳ `editor_identity_id` nào trong `document.content_revisions` (Draft author + Staff minor edits).
- **Mô hình 3-Phase Transaction (`Propagation.NOT_SUPPORTED`):** Không giữ JDBC connection/DB lock qua HTTP I/O gọi S01 (`API-039`) hay S02 (`API-070`). Phase 3 & Phase 5 dùng `FOR UPDATE OF v FOR SHARE OF d, c`, tái kiểm tra `authorization.appliesTo(before, "DOCUMENT_FINAL_APPROVE")`, `before.equals(prepared)`, `expectedRevision`, replay và `validation.requireMatches(before, Instant.now())`.
- **Strong `ETag` & Idempotency:** API-124 chấp nhận `"<versionId>:revision-<n>"` hoặc context ETag của API-123, trả `ETag` mới `"<versionId>:revision-<n+1>"` + `Cache-Control: no-store`. Replay trùng `(tenant, version, actor, idempotencyKey)` + cùng `(expectedRevision, decision, reason, evidenceRefs)` trả nguyên `response_snapshot` + `ETag` ban đầu (vẫn yêu cầu fresh S01 ALLOW, không gọi S02); sai payload/revision trả `409 IDEMPOTENCY_CONFLICT`.
- **Error Matrix (`application/problem+json`, RFC 9457):**
  - API-124: `400` (`INVALID_REQUEST`, `INVALID_IF_MATCH`), `401` (`UNAUTHENTICATED` + `WWW-Authenticate: Bearer`), `403` (`APPROVAL_FORBIDDEN`, `SELF_APPROVAL_FORBIDDEN`), `404` (`DOCUMENT_VERSION_NOT_FOUND`), `405`, `406`, `409` (`STATE_TRANSITION_FORBIDDEN`, `IDEMPOTENCY_CONFLICT`, `REPLAY_SNAPSHOT_UNAVAILABLE`, `SOURCE_CHANGED_REVALIDATION_REQUIRED`, `CONCURRENT_REVIEW`), `412` (`REVISION_CONFLICT`), `415`, `422` (`RETURN_REASON_REQUIRED`, `REVIEW_EVIDENCE_INVALID`, `DUPLICATE_EVIDENCE`, `EVIDENCE_LIMIT_EXCEEDED`, `SOURCE_EVIDENCE_INSUFFICIENT`), `428` (`PRECONDITION_REQUIRED`), `500` (`PERSISTENCE_ERROR`), `503` (`AUTHORIZATION_UNAVAILABLE`, `SOURCE_VALIDATION_UNAVAILABLE`).
  - API-125: `400` (`INVALID_REQUEST`), `401` (`UNAUTHENTICATED`), `403` (`REVIEW_FORBIDDEN`), `404` (`DOCUMENT_VERSION_NOT_FOUND`), `405`, `406`, `500` (`PERSISTENCE_ERROR`), `503` (`AUTHORIZATION_UNAVAILABLE`).

---

## 3. Kết quả kiểm thử & Rà soát nghiệm thu không thiên vị

### 3.1 Lệnh chạy & Kết quả tổng hợp
| Hạng mục kiểm thử | Môi trường / Phạm vi | Lệnh đã chạy | Kết quả |
|---|---|---|---|
| **Full S04 Maven Build & Tests** | **PostgreSQL 17 Testcontainers + Flyway V1→V10 + Mock S01/S02 HTTP stubs** (JDK 25 runtime, compile target Java 21) | `.\mvnw.cmd -B -ntp clean verify` (tại `backend/document-governance-service`) | **PASS — 348/348 tests** (0 failures, 0 errors, 0 skipped; tổng thời gian 05:20 min; tạo JAR thành công) |
| **Migration & RLS Append-Only** | PostgreSQL 17 Testcontainers (`ApprovalMigrationIntegrationTest`, `ReviewMigrationIntegrationTest`) | Bao gồm trong `clean verify` | **PASS — 2/2** (`V1→V10`, CHECK/UNIQUE/index, `ld_s04_app` bị từ chối `UPDATE`/`DELETE` & RLS cross-tenant) |
| **Unit Tests mới (LIV-180)** | `S01FreshApprovalAuthorizationClientTest` (5), `ManagerEligibilityGuardTest` (2), `ManagerDecisionPolicyTest` (4), `ApprovalHistoryMapperTest` (1) | Bao gồm trong `clean verify` | **PASS — 12/12** |
| **Integration Tests mới (LIV-180)** | PostgreSQL 17 Testcontainers + HTTP/Springdoc + Mock S01/S02 (`ManagerDecisionApiIntegrationTest` 8, `ManagerDecisionConcurrencyIdempotencyIntegrationTest` 6, `ApprovalHistoryApiIntegrationTest` 7, `ManagerDecisionRestartIntegrationTest` 1, `ApprovalHistoryRestartIntegrationTest` 1) | Bao gồm trong `clean verify` | **PASS — 23/23** |
| **Regression toàn bộ S04 hiện hữu** | Các API-100..123 + security + policy + client + restart tests trên `develop` | Bao gồm trong `clean verify` | **PASS — 313/313** |
| **OpenAPI & Gateway Static Parity** | Static YAML/JSON & Gateway YAML (`scripts/validate_gateway_openapi.py`) | `C:\Users\admin\anaconda3\python.exe scripts/validate_gateway_openapi.py` | **PASS — 128 APIs; 104 Gateway routes; 26 route groups; 0 internal exposure** |
| **Real Stack E2E & Newman** | **REAL STACK** (S01 + S02 + API Gateway + S04 + PostgreSQL + Redis + Newman live) | Chưa chạy trong phạm vi local session này (chỉ tạo sẵn `liv180-manager-approval-history.postman_collection.json`) | **NOT RUN** *(cần chạy stack S01+S02+Gateway+S04 thực tế để nghiệm thu Golden Flow End-to-End)* |

### 3.2 Đối chiếu Acceptance Criteria (AC1–AC5) & Quyết định D1–D5
| Tiêu chí | Mô tả kiểm chứng | Trạng thái | Ghi chú bằng chứng |
|---|---|---|---|
| **AC1 (API-124 Transitions & Audit)** | 4 quyết định D1 (`FINAL_APPROVE`, `RETURN_TO_STAFF`, `RETURN_TO_DEVELOPER`, `REJECT`), tăng `round_no` đa vòng, `approval_decisions` + `document_audits`, đồng bộ API-122/123 | **PASS** *(TESTCONTAINERS / MOCK UPSTREAM)* | `ManagerDecisionApiIntegrationTest`, `ManagerDecisionRestartIntegrationTest` |
| **AC2 (Security & No-Self-Approval)** | Fresh S01 `API-039` (`DOCUMENT_FINAL_APPROVE`), Tenant Owner/revoked `403`, S01 down `503`, cross-tenant `404`, chặn creator + initiator + draft/minor editor `403 SELF_APPROVAL_FORBIDDEN` | **PASS** *(TESTCONTAINERS / MOCK UPSTREAM)* | `S01FreshApprovalAuthorizationClientTest`, `ManagerEligibilityGuardTest`, `ManagerDecisionApiIntegrationTest` |
| **AC3 (Source Guard & Validation)** | S02 `API-070` chỉ chạy khi `FINAL_APPROVE` (`409` stale / `503` down); `RETURN_*`/`REJECT` vẫn `200` khi S02 stale/down; `reason` bắt buộc (`422`), `evidenceRefs` (`422`), sai state (`409`) | **PASS** *(TESTCONTAINERS / MOCK UPSTREAM)* | `ManagerDecisionPolicyTest`, `ManagerDecisionApiIntegrationTest` |
| **AC4 (Concurrency & Idempotency)** | `If-Match` `428`/`400`/`412`, context ETag từ API-123, exact replay `200` sau chuyển trạng thái/restart, conflict `409`, missing snapshot `409`, multi-thread race an toàn | **PASS** *(TESTCONTAINERS / MOCK UPSTREAM)* | `ManagerDecisionConcurrencyIdempotencyIntegrationTest`, `ManagerDecisionRestartIntegrationTest` |
| **AC5 (API-125 History & Contract)** | `DOCUMENT_SCOPE` (`403`/`404`), phân trang `round_no/decided_at/id ASC`, không trùng/mất trang, rỗng `200`, read-only DB bất biến, OpenAPI runtime/static/Gateway parity | **PASS** *(TESTCONTAINERS / MOCK UPSTREAM + STATIC PARITY)* | `ApprovalHistoryApiIntegrationTest`, `ApprovalHistoryRestartIntegrationTest`, `validate_gateway_openapi.py` |
| **D1–D5 Locked Decisions** | D1 enum 4 giá trị, D2 S02 chỉ ở `FINAL_APPROVE`, D3 fail-closed khi `repo == null`, D4 `DOCUMENT_SCOPE` + sort + no ETag, D5 defer Outbox Flow 2 | **PASS** *(TESTCONTAINERS / MOCK UPSTREAM)* | Xác minh toàn bộ trong unit + Testcontainers integration tests |
| **Real-Stack E2E (S01+S02+GW+S04)** | Chạy thực qua Gateway với JWT S01 thật và SHA S02 thật | **NOT RUN** | Collection Newman đã sẵn sàng; chưa chạy multi-service runtime |

### 3.3 Lỗi phát hiện & xử lý trong quá trình chạy kiểm thử và rà soát `git diff develop..HEAD`
1. **Lỗi compile test (`ObjectAssert.isZero()`)** ở `ManagerDecisionConcurrencyIdempotencyIntegrationTest` vì `scalar(...)` trả `Object` → đã sửa sang `.isEqualTo(0L)` ở commit `11f1ccc`.
2. **Sai lệch parameter OpenAPI API-125** (`ApprovalHistoryController` khai báo `@Parameter(name = "X-Correlation-ID")` khiến Springdoc sinh thêm param so với `api121_get` và `s04-document.yaml`) → đã sửa production code ở commit `8a327d5`.
3. **Lỗi fixture test `auth-absent`** trong `ManagerDecisionApiIntegrationTest` (gọi `UUID.randomUUID()` 2 lần cho path và `If-Match` khiến `VersionEtags.require` trả `412` trước khi vào service trả `404`) → đã sửa fixture dùng chung 1 biến `UUID absent` ở commit `919f785` (không làm yếu assertion).
4. **Cập nhật đếm migration `V10` và giới hạn Hikari pool trong test suite:** `ReviewApiIntegrationTest.java:963` kỳ vọng `flyway_schema_history` có `9` dòng (V1–V9), khi thêm `V10` tăng lên `10`; đồng thời bổ sung `maximum-pool-size=1/2` và `@DirtiesContext(AFTER_CLASS)` cho 3 integration test mới để tránh cạn 100 connection slots của PostgreSQL Testcontainers khi Spring cache nhiều context (commit `919f785`).
5. **Rà soát độc lập `git diff develop..HEAD`:** Xác nhận không rò dữ liệu cross-tenant (`setTenant` đầy đủ trong mọi TX, RLS bật, không giữ lock qua HTTP S01/S02), `AuthorizationDecision.appliesTo(before, "DOCUMENT_FINAL_APPROVE")` truyền đúng action, MapStruct `unmappedTargetPolicy = ERROR`, RFC 9457 không lộ SQL/secret, `approval_decisions`/`document_audits` append-only và API-125 read-only hoàn toàn.

---

## 4. Giả định & Nợ kỹ thuật / Điểm cần lưu ý cho task tiếp theo

1. **D3 — Tài liệu không gắn repository (`repositoryConnectionId == null`):** Theo hợp đồng S01 PR2 `API-039` hiện tại, API-124 fail-closed (`503 AUTHORIZATION_UNAVAILABLE`) đối với version không có `repositoryConnectionId` (không tự hạ xuống `API-038`). Nếu S01 mở rộng `API-039` hỗ trợ repo-free ở sprint sau, S04 cần nâng cấp `S01FreshAuthorizationClient`.
2. **D5 — Outbox event (`CandidateLifecycleOutcome`):** Đã defer sang Flow 2; hiện tại giao dịch API-124 chỉ ghi atomic vào `document_versions`, `approval_decisions` và `document_audits` trong schema `document`.
3. **Real Stack E2E & Newman Execution (`NOT RUN`):** Các kiểm thử hiện tại sử dụng PostgreSQL 17 Testcontainers thật nhưng giả lập S01/S02/JWT (`ReviewAuthorityTestServer`, `ReviewSourceValidationTestConfiguration`). Trước khi đóng Story `LIV-98` hoặc merge PR, cần chạy Newman collection [liv180-manager-approval-history.postman_collection.json](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/tests/postman/liv180-manager-approval-history.postman_collection.json) qua API Gateway với S01 + S02 + PostgreSQL thật.
4. **Phối hợp nhánh & bước kế tiếp:** Đối chiếu xung đột tiềm ẩn với nhánh `origin/feature/LIV-171-172-s3-us04-api` (cũng liên quan Manager approval) trước khi mở PR vào `develop`; các task kế tiếp như **API-127 Publish (`LIV-123`)** có thể đọc trực tiếp trạng thái `APPROVED` (revision tăng từ API-124) và lịch sử từ `approval_decisions` / `approval-history`.
