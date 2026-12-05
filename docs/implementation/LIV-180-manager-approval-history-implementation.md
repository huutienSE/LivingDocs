# LIV-180 — API-124 Manager Final Approval & API-125 Approval History

Kiểm chứng local **05/12/2026, Asia/Bangkok (UTC+7)** trên nhánh `feature/LIV-180-s04-manager-approval-history`, baseline HEAD `992e414` (đã merge `origin/develop` tại `e460077`).
Phạm vi tài liệu: **API-124 — Manager Final Approval** và **API-125 — Approval History**.
[Evidence riêng](LIV-180-test-evidence.json) · [Báo cáo nghiệm thu chi tiết](LIV-180-api124-125-manager-approval-report.md) · [Kịch bản & Cơ chế bảo mật](LIV-180-api124-125-scenarios-and-security-controls.md).

---

## Hành vi nghiệp vụ

### 1. API-124 — `POST /api/v1/document-versions/{versionId}/manager-decisions`

- Xử lý quyết định của Manager đối với version đang ở trạng thái `IN_REVIEW` và `reviewStage = MANAGER_APPROVAL` theo 4 action đã khóa tại **D1**:
  - `FINAL_APPROVE` → `APPROVED` (`reviewStage = null`)
  - `RETURN_TO_STAFF` → `IN_REVIEW` (`reviewStage = STAFF_REVIEW`, bắt buộc `reason` non-blank)
  - `RETURN_TO_DEVELOPER` → `DRAFT` (`reviewStage = null`, bắt buộc `reason` non-blank)
  - `REJECT` → `REJECTED` (`reviewStage = null`, bắt buộc `reason` non-blank)
- Tuân thủ **D2**: chỉ gọi `SourceReviewGuard` (`S02 API-070`) khi `decision == FINAL_APPROVE`; các nhánh `RETURN_TO_STAFF`, `RETURN_TO_DEVELOPER`, `REJECT` bỏ qua S02 source validation để vẫn trả lại/từ chối được khi source drift hoặc S02 tạm gián đoạn.
- Chạy theo mô hình **3-Phase Transaction (`Propagation.NOT_SUPPORTED`)** để không giữ JDBC connection hay lock PostgreSQL qua HTTP I/O:

```text
Gateway/User JWT -> If-Match & @Valid -> API-038 (scope MANAGER + DOCUMENT_FINAL_APPROVE)
-> Phase 1 Read-Only TX (RLS set_config + kiểm tenant/scope) -> đóng TX
-> Phase 2 Ngoài TX: S01 Service JWT -> API-039 fresh evaluate (action=DOCUMENT_FINAL_APPROVE; D3 chặn repo == null)
-> Phase 3 Short TX (FOR UPDATE OF v FOR SHARE OF d, c): kiểm replay, expectedRevision, state, No Self Final Approval, evidenceRefs -> đóng TX
-> Phase 4 Ngoài TX (chỉ khi FINAL_APPROVE): S01 Service JWT -> S02 API-070 validate source SHA/config
-> Phase 5 Final Atomic TX: kiểm lại auth/scope, before.equals(prepared), replay, hạn receipt S02
-> Commit atomic document_versions (@Version, revision+1) + approval_decisions (round_no+1, response_snapshot) + document_audits
-> Trả 200 MANAGER_DECISION_RECORDED + strong ETag mới + Cache-Control: no-store
```

- **Strong `ETag` & Concurrency:** Bắt buộc `If-Match` strong ETag (`"<versionId>:revision-<n>"` hoặc Context ETag từ `API-123` kèm suffix `:context-<sha256>`). Thiếu trả `428`, weak/sai format trả `400`, lệch revision DB trả `412`.
- **Idempotency:** Bắt buộc header `Idempotency-Key` (`^[A-Za-z0-9._:-]{1,128}$`). Exact replay cùng `(tenantId, versionId, actorId, idempotencyKey)` và cùng `(expectedRevision, decision, reason, evidenceRefs)` trả nguyên `response_snapshot` + `ETag` ban đầu (vẫn phải qua fresh S01 `API-039` `ALLOW`, không gọi S02, không ghi thêm DB); sai payload hoặc sai `expectedRevision` trả `409 IDEMPOTENCY_CONFLICT`.

### 2. API-125 — `GET /api/v1/document-versions/{versionId}/approval-history`

- Endpoint **read-only** chạy trong `@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)` với `statement_timeout` cấu hình được.
- Chỉ chấp nhận query parameter allowlist `page` và `size` đơn lẻ không rỗng (`page >= 0`, `1 <= size <= maxPageSize`, `page * size <= Integer.MAX_VALUE`).
- Trả `SuccessResponse<ApprovalHistoryView>` (`code: APPROVAL_HISTORY_LOADED`) sắp xếp tất định theo `round_no ASC, decided_at ASC, approval_decision_id ASC`, kèm `currentState`, `currentReviewStage`, `currentRevision` và pagination metadata; header `Cache-Control: no-store`, **không trả `ETag`**.
- Hỗ trợ đọc an toàn các bản ghi `approval_decisions` legacy pre-V10 (`resulting_* = NULL`, `evidence_refs = []`); thao tác `GET` bất biến 100%, không tạo audit hay sửa dữ liệu.

### 3. Schema Migration `V10` & CI

- [V10__manager_approval_idempotency_and_snapshot.sql](../../backend/document-governance-service/src/main/resources/db/migration/V10__manager_approval_idempotency_and_snapshot.sql) mở rộng bảng `document.approval_decisions` sẵn có với `idempotency_key`, `expected_revision`, `resulting_revision`, `resulting_state`, `resulting_stage`, `evidence_refs`, `response_snapshot`, các constraint kiểm hợp lệ chuyển trạng thái (`ck_approval_decisions_result`, `ck_approval_decisions_evidence`, `ck_approval_response_snapshot`, `uq_approval_decisions_request`, `uq_approval_decisions_revision`) và index `ix_approval_decisions_history`.
- Giữ nguyên quyền runtime append-only cho `ld_s04_app` (chỉ `SELECT, INSERT` và RLS trên cả 15 bảng của schema `document`).
- [backend-ci.yaml](../../.github/workflows/backend-ci.yaml) đã cập nhật bộ đếm Flyway cho `S04 Document` lên `expected_migrations: 10` (`expected_rls_tables: 15`).

---

## Quyền và phạm vi dữ liệu

- **Authentication:** `ReviewSecurityConfiguration` xác thực Bearer JWT qua JWKS/issuer/audience của S01, bắt buộc `sub` là UUID chuẩn; thiếu cấu hình trust fail-closed.
- **API-124 Authorization (`API-038` + fresh `API-039`):**
  - `S01ApprovalAuthorizationClient` lọc grant có đồng thời role `MANAGER` và permission `DOCUMENT_FINAL_APPROVE` trên đúng `(workspaceId, repositoryConnectionId)` (không cộng dồn quyền liên workspace).
  - `S01FreshApprovalAuthorizationClient` luôn gọi tươi S01 `API-039` (`action = "DOCUMENT_FINAL_APPROVE"`, không cache `ALLOW`, kiểm lệch clock tối đa ±5s), kể cả khi exact replay.
  - Theo **D3**, tài liệu `repositoryConnectionId == null` bị chặn fail-closed **`503 AUTHORIZATION_UNAVAILABLE`** trước khi gọi S01 `API-039` (không hạ chuẩn xuống `API-038`).
- **No Self Final Approval (`403 SELF_APPROVAL_FORBIDDEN`):** `ManagerEligibilityGuard` + `FinalApprovalEditorGuard` chặn `FINAL_APPROVE` nếu `actor.identityId` trùng `initiated_by_identity_id`, `creator_actor_ref` (trim + UUID không phân biệt hoa/thường), hoặc có mặt trong `document.content_revisions.editor_identity_id` (gồm cả Draft author và Staff minor edit `LIV-149`).
- **API-125 Read Scope (`D4 DOCUMENT_SCOPE`):** `StaffReadAccessResolver` chỉ gọi `API-038` (không gọi `API-039`), yêu cầu tối thiểu 1 grant chứa đồng thời `DOCUMENT_READ` + `WORKSPACE_VIEW` (`403 REVIEW_FORBIDDEN` nếu thiếu hoàn toàn ở mọi grant, thông báo không lộ từ khóa nội bộ `staff`). Version thuộc tenant khác (RLS `app.tenant_id`), không tồn tại, hoặc ngoài `(workspaceId, repositoryConnectionId)` của read grants cùng trả **`404 DOCUMENT_VERSION_NOT_FOUND`** để chống enumeration.

---

## Kiểm chứng của API-124 & API-125

| Loại bằng chứng | Phạm vi & Môi trường | Kết quả |
|---|---|---|
| **Full S04 Maven Build & Tests** (`mvnw clean verify`) | Toàn bộ `backend/document-governance-service` trên PostgreSQL 17 Testcontainers + Flyway `V1→V10` + RLS thật; mock S01/S02 HTTP stubs | **348 tests PASS** (0 failure, 0 error, 0 skip); gồm **36 tests mới** của LIV-180 (12 unit, 24 integration/migration/concurrency/restart) và 312 regression tests hiện hữu |
| **Isolated Real-Stack Postman / Newman** (`run_liv180_postman.py --newman`) | S01 thật + S02 binding thật + S04 thật + API Gateway thật + Docker PostgreSQL 17 + Redis 8.2; controlled SQL fixtures và loopback HTTPS bridge cho S02 `API-070` | **71 requests / 71 assertions PASS** (0 failed, 0 skipped) across 8 folders (`00`–`07`) |
| **OpenAPI & Gateway Static Parity** (`validate_gateway_openapi.py`) | Đối chiếu `contracts/openapi/*.yaml`, `sprint3-route-inventory.json` và Gateway routes | **PASS** — 128 APIs, 104 Gateway routes, 26 route groups, 0 internal exposure |
| **CI Schema Count Check** (`.github/workflows/backend-ci.yaml`) | Cấu hình verify Flyway + RLS của `S04 Document` (`db_schema: document`) | **PASS** — `expected_migrations: 10`, `expected_rls_tables: 15` (`10:15`) |

- **Những điểm trọng tâm đã kiểm chứng thành công:**
  - Cả 4 quyết định D1 (`FINAL_APPROVE`, `RETURN_TO_STAFF`, `RETURN_TO_DEVELOPER`, `REJECT`), luồng đa vòng kết hợp `API-120 Staff PASS`, đồng bộ `API-122` Approval Queue và `API-123` Approval Context.
  - No Self Final Approval qua `initiated_by_identity_id`, `creator_actor_ref` và `content_revisions.editor_identity_id` (Draft + Staff minor edit).
  - Scope isolation cùng tenant (khác workspace/repository → `API-124` trả `403`, `API-125` trả `404`), cross-tenant RLS (`404`), repo-free D3 (`API-124` `503`, `API-125` `200`), và D2 (`STALE_SHA` chặn `FINAL_APPROVE` `409` nhưng cho phép `RETURN_TO_STAFF` `200`).
  - Concurrency `If-Match` (`428`/`400`/`412`), exact replay (kể cả sau đổi trạng thái và sau restart), `409 IDEMPOTENCY_CONFLICT`, `403` khi mất quyền trước replay, multi-thread race `FOR UPDATE` (chỉ 1 commit), và API-125 pagination tất định + DB timeout `500` sanitized + pool reuse không rò tenant.

### Ma trận mã lỗi (RFC 9457 `application/problem+json`)

| Endpoint | Mã HTTP & Wire `code` |
|---|---|
| **API-124** `POST .../manager-decisions` | `400` (`INVALID_REQUEST`, `INVALID_IF_MATCH`), `401` (`UNAUTHENTICATED`), `403` (`APPROVAL_FORBIDDEN`, `SELF_APPROVAL_FORBIDDEN`), `404` (`DOCUMENT_VERSION_NOT_FOUND`), `405` (`METHOD_NOT_ALLOWED`), `406` (`NOT_ACCEPTABLE`), `409` (`STATE_TRANSITION_FORBIDDEN`, `IDEMPOTENCY_CONFLICT`, `REPLAY_SNAPSHOT_UNAVAILABLE`, `SOURCE_CHANGED_REVALIDATION_REQUIRED`, `CONCURRENT_REVIEW`), `412` (`REVISION_CONFLICT`), `415` (`UNSUPPORTED_MEDIA_TYPE`), `422` (`RETURN_REASON_REQUIRED`, `REVIEW_EVIDENCE_INVALID`, `DUPLICATE_EVIDENCE`, `EVIDENCE_LIMIT_EXCEEDED`, `SOURCE_EVIDENCE_INSUFFICIENT`), `428` (`PRECONDITION_REQUIRED`), `500` (`PERSISTENCE_ERROR`), `503` (`AUTHORIZATION_UNAVAILABLE`, `SOURCE_VALIDATION_UNAVAILABLE`) |
| **API-125** `GET .../approval-history` | `400` (`INVALID_REQUEST`), `401` (`UNAUTHENTICATED`), `403` (`REVIEW_FORBIDDEN`), `404` (`DOCUMENT_VERSION_NOT_FOUND`), `405` (`METHOD_NOT_ALLOWED`), `406` (`NOT_ACCEPTABLE`), `500` (`PERSISTENCE_ERROR`), `503` (`AUTHORIZATION_UNAVAILABLE`) |

---

## Giới hạn còn lại

| Phần | Tác động |
|---|---|
| **S02 `API-070` với GitHub App thật** | `run_liv180_postman.py` chạy S01/S02 binding/S04/Gateway/PostgreSQL/Redis thật nhưng dùng loopback HTTPS bridge cho `/internal/v1/source/validate` (còn `S02SourceReviewValidator` được kiểm đầy đủ qua HTTP wire & receipt validation). Chưa chạy live end-to-end với GitHub App cài trên môi trường staging thật. |
| **Outbox `CandidateLifecycleOutcome` (D5)** | Theo quyết định D5, event bất đồng bộ hậu phê duyệt được defer sang Flow 2; API-124 hiện chỉ commit atomic cục bộ trong PostgreSQL (`document_versions`, `approval_decisions`, `document_audits`). |
| **Fault injection / Revocation / Multi-thread trên multi-service runner** | Các case thu hồi quyền S01 giữa request, sập S01/S02, DB lock timeout, restart persistence và race đa luồng `FOR UPDATE` được chứng minh đầy đủ ở PostgreSQL 17 Testcontainers integration suite (348 tests); chưa chạy ở script multi-service live. |
| **Gateway 401 envelope** | API Gateway trả `401` kèm `WWW-Authenticate: Bearer` với body rỗng cho anonymous/tampered JWT; direct S04 trả đầy đủ RFC 9457 `application/problem+json` `UNAUTHENTICATED`. |
| **Remote CI, FE & Load/SLA** | Nhánh mới chỉ commit local (`git push` chưa chạy), chưa có kiểm thử giao diện FE hoặc đo tải/SLA production; kết quả local không thay thế Owner/QA/reviewer acceptance. |

---

## Tái hiện và nguồn

Chạy từ thư mục gốc repository (sau khi đã `.\mvnw.cmd -B -ntp -DskipTests package` ở `backend/identity-organization-service`, `backend/repository-integration-service`, `backend/document-governance-service`, `infrastructure/api-gateway`):

```powershell
# 1. Full Maven suite (348 tests, PostgreSQL 17 Testcontainers)
cd backend/document-governance-service
.\mvnw.cmd -B -ntp clean verify

# 2. OpenAPI & Gateway static parity
cd ../..
python scripts/validate_gateway_openapi.py

# 3. Chạy tự động Newman 71/71 trên stack cô lập (S01+S02+S04+Gateway+PG17+Redis)
python scripts/run_liv180_postman.py --newman

# 4. Hoặc bật stack cô lập để test thủ công trên Postman Desktop
python scripts/run_liv180_postman.py
```

- Proposal & Kế hoạch: [S04-LIV-180-Proposal-API-124-125.md](../ai-agent/S04/S04-LIV-180-Proposal-API-124-125.md) · [LIV-180_Vertical_Slice_Implementation_Plan.md](../ai-agent/S04/LIV-180_Vertical_Slice_Implementation_Plan.md)
- Tài liệu liên quan: [Báo cáo nghiệm thu LIV-180](LIV-180-api124-125-manager-approval-report.md) · [Kịch bản & Cơ chế bảo mật](LIV-180-api124-125-scenarios-and-security-controls.md)
- Contracts: [s04-document.yaml](../../contracts/openapi/s04-document.yaml) · [s04-document-review.yaml](../../contracts/openapi/s04-document-review.yaml) · [sprint3-route-inventory.json](../../contracts/openapi/sprint3-route-inventory.json)
- Runner & Postman: [run_liv180_postman.py](../../scripts/run_liv180_postman.py) · [Collection (71 requests)](../../tests/postman/liv180-manager-approval-history.postman_collection.json) *(environment `PRIVATE.postman_environment.json` được `run_liv180_postman.py` sinh cục bộ dưới `backend/document-governance-service/target/liv180-postman/`)*
