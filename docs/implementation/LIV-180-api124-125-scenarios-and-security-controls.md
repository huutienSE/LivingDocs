# LIV-180 — Toàn bộ Trường hợp (Scenarios) & Cơ chế Bảo mật cho API-124 & API-125

- **Phạm vi:** `backend/document-governance-service` (**S04 Document Governance**)
  - **API-124 (`api124_post`):** `POST /api/v1/document-versions/{versionId}/manager-decisions`
  - **API-125 (`api125_get`):** `GET /api/v1/document-versions/{versionId}/approval-history`
- **Tài liệu tham chiếu:** [S04-LIV-180-Proposal-API-124-125.md](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/docs/ai-agent/S04/S04-LIV-180-Proposal-API-124-125.md), [LIV-180-api124-125-manager-approval-report.md](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/docs/implementation/LIV-180-api124-125-manager-approval-report.md)

---

## 1. Tổng quan kiến trúc phòng thủ theo lớp (Defense-in-Depth)

### 1.1 Sơ đồ tổng quan các lớp phòng thủ

Hệ thống áp dụng nhiều lớp kiểm soát độc lập (từ Filter/JWT → Controller Transport Validation → S01 Scoped & Fresh Authorization → 3-Phase Transaction & Row Lock → Business & Self-Approval Guards → S02 Source Freshness → PostgreSQL Constraints & RLS). Mọi lớp đều **fail-closed**: lỗi ở bất kỳ lớp nào đều chặn request trước khi ghi DB và trả RFC 9457 `application/problem+json`.

```mermaid
flowchart TD
    Req["HTTP Request + Bearer JWT"] --> L1["Lớp 1: Spring Security Filter Chain<br/>RS256 JWKS, issuer, audience, exp, UUID sub"]
    L1 -- "Thiếu/sai JWT" --> E401["401 UNAUTHENTICATED + WWW-Authenticate: Bearer"]
    L1 --> L2["Lớp 2: Controller Transport & Input Hardening<br/>Path UUID, JSON unknown-props, If-Match, Idempotency-Key, query allowlist"]
    L2 -- "Lỗi cú pháp / thiếu header" --> E400_428["400 / 405 / 406 / 415 / 422 / 428"]

    L2 -- "API-125 GET" --> R1["S01 API-038 StaffReadAccessResolver<br/>+ DocumentReadPolicy (DOCUMENT_READ + WORKSPACE_VIEW)"]
    R1 -- "Rỗng grant / S01 lỗi" --> E403_503["403 REVIEW_FORBIDDEN / 503 AUTHORIZATION_UNAVAILABLE"]
    R1 --> R2["TX Read-Only REPEATABLE_READ<br/>set_config('app.tenant_id') + statement_timeout + permits()"]
    R2 -- "Khác tenant / ngoài scope" --> E404["404 DOCUMENT_VERSION_NOT_FOUND"]
    R2 --> R200["200 APPROVAL_HISTORY_LOADED (no-store, không ETag)"]

    L2 -- "API-124 POST" --> M1["S01 API-038 S01ApprovalAuthorizationClient<br/>(MANAGER + DOCUMENT_FINAL_APPROVE) + ApprovalScope.of()"]
    M1 --> M2["Phase 1 Read-Only TX (đóng trước HTTP)<br/>setTenant + find() + scope.require()"]
    M2 -- "Khác tenant" --> E404
    M2 -- "Ngoài workspace/repo" --> E403["403 APPROVAL_FORBIDDEN"]
    M2 --> M3["Phase 2 (Ngoài TX): S01 API-039 Fresh Auth<br/>Service JWT + actorTokenSha256 + action=DOCUMENT_FINAL_APPROVE<br/>(D3: repo == null -> fail-closed 503)"]
    M3 -- "DENY / S01 down" --> E401_403_503["401 / 403 APPROVAL_FORBIDDEN / 503 AUTHORIZATION_UNAVAILABLE"]
    M3 --> M4["Phase 3 Short TX (FOR UPDATE OF v FOR SHARE OF d, c)<br/>Recheck scope/auth -> Replay Check -> Revision/State -> Eligibility -> Policy -> Evidence"]
    M4 -- "Exact replay" --> M200_REPLAY["200 Original Snapshot + Original ETag"]
    M4 -- "Self-approval" --> E403_SELF["403 SELF_APPROVAL_FORBIDDEN"]
    M4 -- "Stale rev / sai state / thiếu reason" --> E409_412_422["409 / 412 / 422"]
    M4 --> M5["Phase 4 (Ngoài TX): Nếu FINAL_APPROVE<br/>gọi S02 API-070 SourceReviewGuard.requireCurrent()"]
    M5 -- "Stale SHA / S02 down" --> E409_503["409 SOURCE_CHANGED_REVALIDATION_REQUIRED / 503 SOURCE_VALIDATION_UNAVAILABLE"]
    M5 --> M6["Phase 5 Final Atomic TX (FOR UPDATE / SHARE)<br/>Recheck auth + before.equals(prepared) + replay + validation.requireMatches<br/>UPDATE document_versions (@Version) + INSERT approval_decisions + INSERT document_audits"]
    M6 --> M200["200 MANAGER_DECISION_RECORDED + New ETag + Cache-Control: no-store"]
```

### 1.2 Các sơ đồ Sequence theo Happy Case & Bad Case

#### 1.2.1 Happy Cases (Luồng thành công)

##### Happy 1 — API-124 `FINAL_APPROVE` (3-Phase Transaction chuẩn)

```mermaid
sequenceDiagram
    autonumber
    actor Manager
    participant S04 as S04 (API-124)
    participant S01 as S01 (API-038 / API-039)
    participant S02 as S02 (API-070)
    participant DB as PostgreSQL (RLS + Locks)

    Manager->>S04: POST /manager-decisions (FINAL_APPROVE, If-Match, Idempotency-Key)
    S04->>S04: VersionEtags.require(If-Match) + Bean Validation (@Valid)
    S04->>S01: GET /api/v1/users/me/access-context (API-038)
    S01-->>S04: AccessContext (có grant MANAGER + DOCUMENT_FINAL_APPROVE)

    Note over S04,DB: Phase 1 - Read-Only TX (đóng trước mọi HTTP call tới S01/S02)
    S04->>DB: set_config('app.tenant_id') + find(versionId, forUpdate=false)
    DB-->>S04: DocumentVersion (trong scope workspace & repository)

    Note over S04,S01: Phase 2 - Ngoài TX: S01 Fresh Authorization (API-039)
    S04->>S01: POST /internal/v1/auth/service-tokens + /authorization/evaluate
    S01-->>S04: ALLOW tươi (applied=true, clock lệch <= 5s)

    Note over S04,DB: Phase 3 - Short TX (khóa hàng + kiểm Eligibility & Evidence)
    S04->>DB: setTenant + FOR UPDATE OF v FOR SHARE OF d, c
    S04->>S04: Kiểm replay, expectedRevision, state IN_REVIEW/MANAGER_APPROVAL
    S04->>S04: ManagerEligibilityGuard (creator, initiator, content_revisions độc lập)
    S04->>DB: Kiểm hasEvidence(tenantId, versionId, evidenceRefs) -> Đóng Phase 3 TX

    Note over S04,S02: Phase 4 - Ngoài TX: S02 Source Freshness (API-070, D2)
    S04->>S02: POST /internal/v1/source-validations (SourceReviewGuard)
    S02-->>S04: Source current (SHA & config khớp)

    Note over S04,DB: Phase 5 - Final Atomic TX
    S04->>DB: setTenant + FOR UPDATE / SHARE + recheck auth, prepared, replay & S02
    S04->>DB: UPDATE document_versions (APPROVED, stage=NULL, revision+1)
    S04->>DB: INSERT approval_decisions (round_no+1, response_snapshot) + document_audits
    S04-->>Manager: 200 MANAGER_DECISION_RECORDED + New ETag + Cache-Control: no-store
```

##### Happy 2 — API-124 `RETURN_*` / `REJECT` & Luồng đa vòng (D2 bỏ qua S02)

```mermaid
sequenceDiagram
    autonumber
    actor Manager
    actor Staff
    participant S04 as S04 (API-124 & API-120)
    participant DB as PostgreSQL (RLS)

    Note over Manager,DB: Vòng 1 - Manager trả về Staff (hoặc Developer / Reject) kể cả khi source drift
    Manager->>S04: POST /manager-decisions (RETURN_TO_STAFF, reason, If-Match: rev-0)
    S04->>S04: API-038 + API-039 ALLOW & kiểm reason không rỗng
    Note over S04: Quy tắc D2 - RETURN_* và REJECT KHÔNG gọi S02 API-070
    S04->>DB: Atomic TX -> IN_REVIEW / STAFF_REVIEW, rev=1 + approval_decisions(round_no=1)
    S04-->>Manager: 200 MANAGER_DECISION_RECORDED (ETag: revision-1)

    Note over Staff,DB: Staff rà soát lại qua API-120 và PASS lên Manager
    Staff->>S04: POST /staff-decisions (PASS, evidenceRefs, If-Match: revision-1)
    S04->>DB: Atomic TX -> IN_REVIEW / MANAGER_APPROVAL, rev=2
    S04-->>Staff: 200 STAFF_REVIEW_RECORDED (ETag: revision-2)

    Note over Manager,DB: Vòng 2 - Manager FINAL_APPROVE (kiểm S02 API-070 tại Phase 4)
    Manager->>S04: POST /manager-decisions (FINAL_APPROVE, If-Match: revision-2)
    S04->>DB: Atomic TX -> APPROVED / NULL, rev=3 + approval_decisions(round_no=2)
    S04-->>Manager: 200 MANAGER_DECISION_RECORDED (ETag: revision-3)
```

##### Happy 3 — API-124 Exact Idempotency Replay

```mermaid
sequenceDiagram
    autonumber
    actor Manager
    participant S04 as S04 (API-124)
    participant S01 as S01 (API-038 / API-039)
    participant DB as PostgreSQL (approval_decisions)

    Manager->>S04: POST /manager-decisions (cùng Idempotency-Key, If-Match & payload)
    S04->>S01: API-038 + Fresh API-039 (bắt buộc ALLOW cả khi replay)
    S01-->>S04: ALLOW tươi

    S04->>DB: Phase 3 lock version + findRequest(tenantId, versionId, actorId, key)
    DB-->>S04: Trùng 100% decision, reason, evidenceRefs, expectedRevision & có snapshot
    Note over S04,DB: Trả snapshot ngay trước kiểm state/revision và KHÔNG gọi S02, KHÔNG ghi row mới
    S04-->>Manager: 200 Original JSON Envelope + Original ETag + Cache-Control: no-store
```

##### Happy 4 — API-125 Approval History Read-Only (`DOCUMENT_SCOPE` & Pagination)

```mermaid
sequenceDiagram
    autonumber
    actor Reader as Reader (Dev / Staff / Manager)
    participant S04 as S04 (API-125)
    participant S01 as S01 (API-038)
    participant DB as PostgreSQL (REPEATABLE_READ + RLS)

    Reader->>S04: GET /api/v1/document-versions/{versionId}/approval-history?page=0&size=20
    S04->>S04: Kiểm allowlist query params (chỉ page, size đơn lẻ không rỗng)
    S04->>S01: GET /api/v1/users/me/access-context (API-038)
    Note over S04,S01: Quy tắc D4 - API-125 KHÔNG gọi API-039
    S01-->>S04: AccessContext (DocumentReadPolicy.grants có DOCUMENT_READ hoặc WORKSPACE_VIEW)

    S04->>DB: Mở TX readOnly + REPEATABLE_READ + setTenant + set statement_timeout
    S04->>DB: DocumentVersionRepository.find(versionId, tenantId, false)
    DB-->>S04: Version tồn tại trong tenant & thuộc DOCUMENT_SCOPE

    S04->>DB: SELECT approval_decisions ORDER BY round_no ASC, decided_at ASC, approval_decision_id ASC
    DB-->>S04: Page<ApprovalDecisionEntity> (append-only immutable rows)
    S04-->>Reader: 200 APPROVAL_HISTORY_LOADED (Cache-Control: no-store, KHÔNG có ETag)
```

#### 1.2.2 Bad Cases (Các kịch bản lỗi & bảo mật)

##### Bad 1 — API-124 Auth, Scope, Revocation, Cross-Tenant & D3 Repo-Free

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant S04 as S04 (API-124)
    participant S01 as S01 (API-038 / API-039)
    participant DB as PostgreSQL (RLS)

    alt Thiếu/sai JWT hoặc S01 API-038 trả 401
        Client->>S04: POST /manager-decisions (token lỗi)
        S04-->>Client: 401 UNAUTHENTICATED
    else Không có grant MANAGER + DOCUMENT_FINAL_APPROVE trong tenant
        Client->>S04: POST /manager-decisions (Developer / Staff)
        S04->>S01: API-038
        S01-->>S04: Không có grant phù hợp
        S04-->>Client: 403 APPROVAL_FORBIDDEN
    else Phiên bản thuộc tenant khác hoặc không tồn tại (RLS)
        Client->>S04: POST /manager-decisions (versionId tenant khác)
        S04->>DB: Phase 1 find(versionId) với app.tenant_id
        DB-->>S04: Empty (bị RLS chặn)
        S04-->>Client: 404 DOCUMENT_VERSION_NOT_FOUND
    else Ngoài phạm vi workspaceId / repositoryConnectionId được cấp
        Client->>S04: POST /manager-decisions (ngoài scope)
        S04-->>Client: 403 APPROVAL_FORBIDDEN
    else Quy tắc D3 - version.repositoryConnectionId == null (repo-free)
        Client->>S04: POST /manager-decisions (document không gắn repo)
        Note over S04,S01: Fail-closed trước khi gọi API-039 (0 HTTP call)
        S04-->>Client: 503 AUTHORIZATION_UNAVAILABLE
    else S01 API-039 trả DENY (vừa bị thu hồi quyền) hoặc timeout/lệch clock > 5s
        Client->>S04: POST /manager-decisions
        S04->>S01: API-039 evaluate(DOCUMENT_FINAL_APPROVE)
        S01-->>S04: DENY hoặc 5xx / timeout
        S04-->>Client: 403 APPROVAL_FORBIDDEN hoặc 503 AUTHORIZATION_UNAVAILABLE
    end
```

##### Bad 2 — API-124 No Self Final Approval (`403 SELF_APPROVAL_FORBIDDEN`)

```mermaid
sequenceDiagram
    autonumber
    actor SelfManager as Manager (từng tham gia vòng đời)
    participant S04 as S04 (API-124)
    participant Guard as ManagerEligibilityGuard
    participant DB as PostgreSQL (content_revisions)

    SelfManager->>S04: POST /manager-decisions (FINAL_APPROVE, If-Match, Idempotency-Key)
    S04->>S04: Phase 1 & Phase 2 (S01 API-038 + API-039 ALLOW)
    S04->>DB: Phase 3 lock version + load creator/initiator & content_revisions.editor_identity_id
    DB-->>S04: initiated_by_identity_id, creator_actor_ref, danh sách editor_identity_id
    S04->>Guard: Kiểm eligibility khi decision == FINAL_APPROVE

    alt Actor là creator, initiator, draft editor hoặc Staff minor editor
        Guard-->>S04: Throw StaffEditException.selfApproval()
        Note over S04: Đóng Phase 3 TX ngay, KHÔNG gọi S02 API-070 và KHÔNG ghi DB
        S04-->>SelfManager: 403 SELF_APPROVAL_FORBIDDEN
    end
```

##### Bad 3 — API-124 Source Drift & S02 Outage trên `FINAL_APPROVE`

```mermaid
sequenceDiagram
    autonumber
    actor Manager
    participant S04 as S04 (API-124)
    participant S02 as S02 (API-070)
    participant DB as PostgreSQL (RLS)

    Manager->>S04: POST /manager-decisions (FINAL_APPROVE, If-Match: rev-0)
    S04->>S04: Phase 1-3 hợp lệ (TX Phase 3 đã đóng hoàn toàn trước khi gọi S02)

    alt Branch head SHA hoặc source config thay đổi so với sourceCommitSha
        S04->>S02: Phase 4 requireCurrent(prepared)
        S02-->>S04: Source mismatch / drift
        S04-->>Manager: 409 SOURCE_CHANGED_REVALIDATION_REQUIRED (không mutate DB)
    else S02 timeout / 5xx / validation hết hạn (expiresAt <= now)
        S04->>S02: Phase 4 requireCurrent(prepared)
        S02-->>S04: Unavailable / expired
        S04-->>Manager: 503 SOURCE_VALIDATION_UNAVAILABLE (không mutate DB)
    else S02 current ở Phase 4 nhưng version thay đổi trước Phase 5
        S04->>S02: Phase 4 -> current
        S04->>DB: Phase 5 phát hiện !before.equals(prepared) hoặc state/rev đã đổi
        S04-->>Manager: 412 REVISION_CONFLICT / 409 INVALID_STATE_TRANSITION (rollback sạch)
    end
```

##### Bad 4 — API-124 Precondition `If-Match`, State Machine & Validation

```mermaid
sequenceDiagram
    autonumber
    actor Manager
    participant S04 as S04 (API-124)
    participant DB as PostgreSQL (RLS)

    alt Thiếu header If-Match
        Manager->>S04: POST /manager-decisions (không có If-Match)
        S04-->>Manager: 428 PRECONDITION_REQUIRED
    else If-Match sai định dạng (rỗng, *, weak W/, multi-tag, non-number)
        Manager->>S04: POST /manager-decisions (If-Match: W/"revision-0")
        S04-->>Manager: 400 INVALID_IF_MATCH
    else Thiếu Idempotency-Key / JSON lỗi / decision lạ / trùng evidenceRefs
        Manager->>S04: POST /manager-decisions (payload không hợp lệ)
        S04-->>Manager: 400 INVALID_REQUEST
    else RETURN_* hoặc REJECT thiếu/blank reason
        Manager->>S04: POST /manager-decisions (RETURN_TO_STAFF, reason="")
        S04-->>Manager: 422 RETURN_REASON_REQUIRED
    else If-Match đúng format nhưng lệch revision hiện tại
        Manager->>S04: POST /manager-decisions (If-Match: "revision-0", DB đang rev=1)
        S04->>DB: Phase 3 kiểm expectedRevision != before.revision
        S04-->>Manager: 412 REVISION_CONFLICT
    else Sai trạng thái (DRAFT / STAFF_REVIEW / APPROVED / REJECTED) hoặc thiếu evidenceRefs trên DB
        Manager->>S04: POST /manager-decisions (sai state hoặc evidenceId không tồn tại)
        S04->>DB: Phase 3 kiểm state / hasEvidence
        S04-->>Manager: 409 INVALID_STATE_TRANSITION hoặc 400 INVALID_REQUEST
    end
```

##### Bad 5 — API-124 Idempotency Conflict & Concurrency Race (`FOR UPDATE`)

```mermaid
sequenceDiagram
    autonumber
    actor Manager1 as Manager 1 (Retry / Thread A)
    actor Manager2 as Manager 2 (Thread B)
    participant S04 as S04 (API-124)
    participant DB as PostgreSQL (approval_decisions + FOR UPDATE)

    Note over Manager1,DB: Kịch bản 5A - Idempotency Conflict (cùng Key nhưng khác payload hoặc expectedRevision)
    Manager1->>S04: POST /manager-decisions (cùng Idempotency-Key, khác reason / decision / If-Match)
    S04->>DB: Phase 3 findRequest(tenant, version, actor, key) -> khác request_hash/revision
    S04-->>Manager1: 409 IDEMPOTENCY_CONFLICT (không ghi mới, không mutate version)

    Note over Manager1,DB: Kịch bản 5B - Race Condition 2 Manager duyệt đồng thời với cùng If-Match rev-0
    par Thread A (key-A)
        Manager1->>S04: POST /manager-decisions (key-A, If-Match: rev-0)
    and Thread B (key-B)
        Manager2->>S04: POST /manager-decisions (key-B, If-Match: rev-0)
    end
    S04->>DB: Thread A giữ FOR UPDATE OF v tại Phase 5 -> commit APPROVED rev=1
    S04-->>Manager1: 200 MANAGER_DECISION_RECORDED (ETag: revision-1)
    S04->>DB: Thread B nhận lock sau Thread A -> đọc before.revision == 1 != expectedRevision (0)
    S04-->>Manager2: 412 REVISION_CONFLICT (rollback sạch, DB chỉ có đúng 1 decision)
```

##### Bad 6 — API-125 Approval History Bad Cases

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant S04 as S04 (API-125)
    participant S01 as S01 (API-038)
    participant DB as PostgreSQL (REPEATABLE_READ + RLS)

    alt Query param lạ / trùng / rỗng / page < 0 / size <= 0 / size > max / versionId sai UUID
        Client->>S04: GET /approval-history?sort=desc hoặc size=1000
        S04-->>Client: 400 INVALID_REQUEST
    else JWT lỗi (401) hoặc S01 API-038 unavailable (503) hoặc không có read grant (403)
        Client->>S04: GET /approval-history
        S04->>S01: API-038
        S04-->>Client: 401 UNAUTHENTICATED / 503 AUTHORIZATION_UNAVAILABLE / 403 REVIEW_FORBIDDEN
    else Phiên bản khác tenant (RLS) hoặc ngoài workspace/repository grant
        Client->>S04: GET /approval-history (ngoài tenant hoặc ngoài DOCUMENT_SCOPE)
        S04->>DB: REPEATABLE_READ + setTenant + find(versionId)
        S04-->>Client: 404 DOCUMENT_VERSION_NOT_FOUND
    else Lỗi DB hoặc query timeout trong PostgreSQL
        Client->>S04: GET /approval-history
        S04->>DB: SELECT approval_decisions -> DataAccessException / timeout
        S04-->>Client: 500 PERSISTENCE_ERROR (sanitized ProblemDetail, không lộ SQL/tenant)
    end
```

---

## 2. 8 nhóm cơ chế bảo mật & toàn vẹn dữ liệu đã sử dụng

| # | Cơ chế | Lớp / Thành phần thực thi | Mục tiêu bảo vệ & Cách hoạt động |
|---|---|---|---|
| **1** | **RS256 JWT Trust & Fail-Closed Security Filter** | [ReviewSecurityConfiguration.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/security/ReviewSecurityConfiguration.java) | Xác thực chữ ký JWKS, `issuer`, `audience`, `exp`, và bắt buộc `sub` là canonical UUID (`UUID.fromString(sub).toString().equals(sub)`). Nếu thiếu cấu hình `issuer`/`jwks`/`audience`, `JwtDecoder` trả `BadJwtException` (fail-closed). Mọi endpoint ngoài allowlist đều `.anyRequest().denyAll()`. |
| **2** | **Ủy quyền 2 tầng S01 (`API-038` Scope + `API-039` Fresh Service-JWT)** | [S01ApprovalAuthorizationClient.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/client/S01ApprovalAuthorizationClient.java), [S01FreshAuthorizationClient.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/client/S01FreshAuthorizationClient.java), [S01FreshApprovalAuthorizationClient.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/client/S01FreshApprovalAuthorizationClient.java), [StaffReadAccessResolver.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/security/StaffReadAccessResolver.java), [DocumentReadPolicy.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/security/DocumentReadPolicy.java), [ApprovalScope.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/model/ApprovalScope.java) | **Không tin header role/tenant từ client** và **không cộng dồn quyền giữa các workspace**. **API-124** dùng `API-038` lọc grant có cả `MANAGER` + `DOCUMENT_FINAL_APPROVE`, sau đó luôn gọi **tươi** S01 `API-039` với `action = "DOCUMENT_FINAL_APPROVE"` kèm Service JWT (`s04:<workloadSecret>`) gắn `actorTokenSha256` và `(tenantId, workspaceId, repositoryConnectionId)` (không cache `ALLOW`, kiểm tra `evaluatedAt` lệch tối đa ±5s). Theo **D3**, tài liệu `repositoryConnectionId == null` bị từ chối fail-closed `503 AUTHORIZATION_UNAVAILABLE`. **API-125** dùng `API-038` theo **D4** (`DOCUMENT_READ` + `WORKSPACE_VIEW` trong cùng 1 workspace grant), không lộ sự tồn tại của version ngoài scope (`404`). |
| **3** | **Cô lập Multi-Tenant bằng PostgreSQL RLS + Explicit Filter** | [DocumentVersionRepository.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/repository/DocumentVersionRepository.java) (`setTenant`), [V1__create_document_governance_tables.sql](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/resources/db/migration/V1__create_document_governance_tables.sql) | Mọi transaction đặt `SELECT set_config('app.tenant_id', :tenant, true)` (`is_local = true` — tự xóa khi commit/rollback, chống rò rỉ khi Hikari tái sử dụng connection). Các bảng trong schema `document` bật `ENABLE ROW LEVEL SECURITY` với policy `tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID` cho runtime role `ld_s04_app` (không có `BYPASSRLS`), kết hợp `WHERE tenant_id = :tenant` ở tầng JPA/SQL. |
| **4** | **No Self Final Approval (Chống tự phê duyệt toàn diện)** | [ManagerEligibilityGuard.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/security/ManagerEligibilityGuard.java), [FinalApprovalEditorGuard.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/security/FinalApprovalEditorGuard.java) | Khi `decision == FINAL_APPROVE`, kiểm tra danh tính `actor.identityId()` trên chính `DocumentVersion` (độc lập với UI role đang chọn): chặn `403 SELF_APPROVAL_FORBIDDEN` nếu trùng `initiated_by_identity_id`, trùng `creator_actor_ref` (trim + UUID không phân biệt hoa/thường), hoặc có mặt trong `document.content_revisions.editor_identity_id` (gồm cả tác giả Draft ban đầu lẫn Staff thực hiện Minor Edit ở `LIV-149`). |
| **5** | **Xác minh tính hiện hành của Source (S02 `API-070` Guard)** | [SourceReviewGuard.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/service/SourceReviewGuard.java), [SourceReviewValidation.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/model/SourceReviewValidation.java) | Theo **D2**, chỉ chạy khi `decision == FINAL_APPROVE` và version gắn repository. Xác minh S02 trả `validatedHeadSha` khớp `version.sourceSha()`, khớp `tenantId/workspaceId/versionId/revision/repositoryConnectionId/targetKind/targetRef/configRevision` và chưa hết hạn (`checkedAt <= now < expiresAt`). Lệch SHA → `409 SOURCE_CHANGED_REVALIDATION_REQUIRED`; S02 lỗi/hết hạn/thiếu config → `503 SOURCE_VALIDATION_UNAVAILABLE`. Được tái kiểm trong Phase 5 trước khi commit. |
| **6** | **3-Phase Transaction + Pessimistic Row Lock + Optimistic `If-Match`** | [DocumentApprovalDecisionServiceImpl.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/service/impl/DocumentApprovalDecisionServiceImpl.java), [VersionEtags.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/controller/VersionEtags.java), [DocumentVersionEntity.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/entity/DocumentVersionEntity.java) (`@Version`) | Service chạy `Propagation.NOT_SUPPORTED` để **không giữ DB lock qua HTTP I/O** sang S01/S02. Phase 3 & Phase 5 dùng `FOR UPDATE OF v FOR SHARE OF d, c` khóa hàng version và đóng băng scope (`documents`, `document_collections`), kiểm tra `If-Match` strong ETag (`"<versionId>:revision-<n>"` hoặc context ETag của API-123), kiểm tra `before.equals(prepared)` (chống thay đổi giữa chừng khi đang gọi HTTP), `authorization.appliesTo(before, "DOCUMENT_FINAL_APPROVE")`, và JPA `@Version` `flush()`. |
| **7** | **Idempotency Replay & Append-Only Database Immutability** | [V10__manager_approval_idempotency_and_snapshot.sql](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/resources/db/migration/V10__manager_approval_idempotency_and_snapshot.sql), [ApprovalDecisionEntity.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/entity/ApprovalDecisionEntity.java) (`@Immutable`), [JacksonApprovalSnapshotCodec.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/mapper/JacksonApprovalSnapshotCodec.java) | Ràng buộc `uq_approval_decisions_request (tenant_id, document_version_id, approver_identity_id, idempotency_key)` & `uq_approval_decisions_revision`, `ck_approval_decisions_result` khóa cứng 4 cặp `(decision, resulting_state, resulting_stage)` và `resulting_revision = expected_revision + 1`. Lưu `response_snapshot` JSONB để replay trả nguyên envelope + ETag cũ. Role `ld_s04_app` chỉ có quyền `SELECT, INSERT` (không `UPDATE`/`DELETE`) trên `approval_decisions` và `document_audits`. |
| **8** | **Input Hardening, Read-Only Isolation & Chống rò rỉ thông tin** | [ManagerDecisionRequest.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/dto/request/ManagerDecisionRequest.java), [ApprovalHistoryController.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/controller/ApprovalHistoryController.java), [ApprovalHistoryServiceImpl.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/service/impl/ApprovalHistoryServiceImpl.java), [ReviewExceptionHandler.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/exception/ReviewExceptionHandler.java), [ApprovalHistoryExceptionHandler.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/exception/ApprovalHistoryExceptionHandler.java), [ApiProblems.java](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/backend/document-governance-service/src/main/java/com/livingdocs/document/exception/ApiProblems.java) | `fail-on-unknown-properties: true` + `additionalProperties = FALSE`; validate `Idempotency-Key` regex `^[A-Za-z0-9._:-]{1,128}$`, `evidenceRefs` tối đa 100 & không trùng (`@UniqueEvidenceRefs`), kiểm tra membership `(tenant_id, version_id)` trong DB; API-125 từ chối param lạ/trùng/rỗng và chạy trong `@Transactional(readOnly = true, isolation = REPEATABLE_READ)` với `statement_timeout` (`queryTimeoutMs`); mọi response đặt `Cache-Control: no-store`; mọi lỗi qua `ApiProblems` theo chuẩn RFC 9457 (`urn:livingdocs:problem:...`, `urn:uuid:...`, `code`, `correlationId`), không rò SQL/constraint/token/stacktrace. |

---

## 3. Bảng liệt kê toàn bộ các trường hợp có thể xảy ra

### Nhóm A — API-124: Luồng thành công (Happy Paths & Multi-Round)

| Mã | Trường hợp / Điều kiện | Cơ chế bảo mật / Guard đi qua | HTTP Status & Wire Code | Kết quả DB & Headers | Test kiểm chứng |
|---|---|---|---|---|---|
| **A1** | `FINAL_APPROVE` bởi Manager độc lập, đủ quyền tươi S01, version đang ở `IN_REVIEW / MANAGER_APPROVAL`, S02 SHA khớp | JWT + `API-038` + `API-039` (`ALLOW`) + `ManagerEligibilityGuard` + `ManagerDecisionPolicy` + `SourceReviewGuard` (`API-070`) + atomic TX | `200 OK` · `MANAGER_DECISION_RECORDED` | `state=APPROVED`, `review_stage=NULL`, `revision=n+1`; ghi `approval_decisions` (`round_no=max+1`, `response_snapshot`) & `document_audits` (`MANAGER_FINAL_APPROVE`, `sourceValidation`, `authorization`); `ETag` mới + `Cache-Control: no-store`; biến mất khỏi API-122 queue, API-123 `awaitingManagerDecision=false` | `ManagerDecisionApiIntegrationTest` |
| **A2** | `RETURN_TO_STAFF` kèm `reason` non-blank (kể cả khi S02 source đã stale hoặc S02 down) | JWT + `API-038` + `API-039` + `ManagerDecisionPolicy` (**D2** bỏ qua S02) | `200 OK` · `MANAGER_DECISION_RECORDED` | `state=IN_REVIEW`, `review_stage=STAFF_REVIEW`, `revision=n+1`; lưu verbatim `reason`; 0 call sang S02; `ETag` mới; biến mất khỏi API-122 queue | `ManagerDecisionApiIntegrationTest` |
| **A3** | `RETURN_TO_DEVELOPER` kèm `reason` non-blank (kể cả khi S02 down) | JWT + `API-038` + `API-039` + `ManagerDecisionPolicy` (**D2** bỏ qua S02) | `200 OK` · `MANAGER_DECISION_RECORDED` | `state=DRAFT`, `review_stage=NULL`, `revision=n+1`; 0 call sang S02; `ETag` mới | `ManagerDecisionApiIntegrationTest` |
| **A4** | `REJECT` kèm `reason` non-blank (kể cả khi S02 down) | JWT + `API-038` + `API-039` + `ManagerDecisionPolicy` (**D2** bỏ qua S02) | `200 OK` · `MANAGER_DECISION_RECORDED` | `state=REJECTED`, `review_stage=NULL`, `revision=n+1`; 0 call sang S02; `ETag` mới | `ManagerDecisionApiIntegrationTest` |
| **A5** | Luồng đa vòng: `RETURN_TO_STAFF` (vòng 1) → Staff `PASS` (API-120) → `FINAL_APPROVE` (vòng 2) | Row lock `FOR UPDATE` + `nextRound()` (`COALESCE(MAX(round_no), 0) + 1`) | `200 OK` · `MANAGER_DECISION_RECORDED` | `round_no` tăng liên tục `1, 2`; `revision` tăng theo từng bước `0 → 1 → 2 → 3` | `ManagerDecisionApiIntegrationTest` |
| **A6** | Client gửi `If-Match` là **Context ETag** nhận từ API-123 (`"<versionId>:revision-<n>:context-<64hex>"`) | `VersionEtags.require` regex hỗ trợ suffix `:context-<sha256>` và kiểm embedded revision | `200 OK` · `MANAGER_DECISION_RECORDED` | Chấp nhận revision hợp lệ; trả `ETag` version chuẩn `"<versionId>:revision-<n+1>"` | `ManagerDecisionConcurrencyIdempotencyIntegrationTest` |

---

### Nhóm B — API-124: Authentication, Authorization Scope, Revocation, Cross-Tenant & D3

| Mã | Trường hợp / Điều kiện | Cơ chế bảo mật / Guard chặn | HTTP Status & Wire Code | Kết quả DB & Headers | Test kiểm chứng |
|---|---|---|---|---|---|
| **B1** | Thiếu `Authorization` header, JWT hết hạn, sai chữ ký, sai `issuer`/`audience`, hoặc `sub` không phải UUID | `ReviewSecurityConfiguration` (`JwtDecoder` + `AuthenticationEntryPoint`) | `401` · `UNAUTHENTICATED` | Không chạm DB; header `WWW-Authenticate: Bearer` | `ManagerDecisionApiIntegrationTest` |
| **B2** | S01 `API-038` hoặc `API-039` trả HTTP `401 UNAUTHENTICATED` | `S01ApprovalAuthorizationClient` / `S01FreshApprovalAuthorizationClient` | `401` · `UNAUTHENTICATED` | Không chạm write TX; header `WWW-Authenticate: Bearer` | `S01FreshApprovalAuthorizationClientTest` |
| **B3** | Actor là Staff, Developer, hoặc **Tenant Owner không có Manager workspace grant** | `S01ApprovalAuthorizationClient` (lọc `MANAGER` + `DOCUMENT_FINAL_APPROVE`) + `ApprovalScope.of` | `403` · `APPROVAL_FORBIDDEN` | Không mutate DB | `ManagerDecisionApiIntegrationTest` |
| **B4** | Manager có grant ở Workspace A hoặc Repo A nhưng gọi lên version thuộc Workspace B hoặc Repo B (cùng tenant) | `ApprovalScope.require` (không cộng dồn grant giữa các workspace) | `403` · `APPROVAL_FORBIDDEN` | Không mutate DB | `ManagerDecisionApiIntegrationTest` |
| **B5** | JWT cũ còn hạn và `API-038` còn grant, nhưng quyền vừa bị thu hồi ở S01 (`API-039` trả `DENY`) | `S01FreshApprovalAuthorizationClient` (`API-039` không cache `ALLOW`) | `403` · `APPROVAL_FORBIDDEN` | Không mutate DB | `ManagerDecisionApiIntegrationTest`, `S01FreshApprovalAuthorizationClientTest` |
| **B6** | Version không tồn tại hoặc thuộc **Tenant khác** | Phase 1 `setTenant(actor.tenantId())` + RLS + `WHERE tenant_id = :tenant` | `404` · `DOCUMENT_VERSION_NOT_FOUND` | Không lộ sự tồn tại của version tenant khác; không mutate DB | `ManagerDecisionApiIntegrationTest` |
| **B7** | S01 `API-038` hoặc `API-039` down (`503`/timeout), lỗi 400/403/302, sai payload, lệch `action`/`tenant`/`workspace`/`repo`, lệch clock > 5s, body quá 256KB, hoặc thiếu workload secret | `S01FreshAuthorizationClient` fail-closed + `ApprovalAuthorizationUnavailableException` | `503` · `AUTHORIZATION_UNAVAILABLE` | Không mutate DB; không rò secret/URL upstream | `ManagerDecisionApiIntegrationTest`, `S01FreshApprovalAuthorizationClientTest` |
| **B8** | Tài liệu **không gắn repository** (`repository_connection_id IS NULL`) trên API-124 (**D3**) | `S01FreshAuthorizationClient` từ chối `repositoryConnectionId == null` (không hạ chuẩn sang `API-038`) | `503` · `AUTHORIZATION_UNAVAILABLE` | 0 HTTP call sang S01 `API-039`; không mutate DB | `ManagerDecisionApiIntegrationTest`, `S01FreshApprovalAuthorizationClientTest` |

---

### Nhóm C — API-124: No Self Final Approval (Chống tự phê duyệt)

| Mã | Trường hợp / Điều kiện | Cơ chế bảo mật / Guard chặn | HTTP Status & Wire Code | Kết quả DB & Headers | Test kiểm chứng |
|---|---|---|---|---|---|
| **C1** | Manager chính là người khởi tạo version (`actorId == initiated_by_identity_id`) khi gọi `FINAL_APPROVE` | `ManagerEligibilityGuard.requireEligible` | `403` · `SELF_APPROVAL_FORBIDDEN` | Không mutate DB; 0 call sang S02 | `ManagerEligibilityGuardTest`, `ManagerDecisionApiIntegrationTest` |
| **C2** | `initiated_by_identity_id` là `NULL`, nhưng `creator_actor_ref` khớp `actorId` (kể cả viết HOA / có khoảng trắng) | `ManagerEligibilityGuard.matchesActorRef` (trim + `UUID.fromString`) | `403` · `SELF_APPROVAL_FORBIDDEN` | Không mutate DB; 0 call sang S02 | `ManagerEligibilityGuardTest`, `ManagerDecisionApiIntegrationTest` |
| **C3** | Manager là tác giả nội dung Draft trong `document.content_revisions` (`editor_identity_id == actorId`) | `ManagerEligibilityGuard` → `FinalApprovalEditorGuard.requireNotEditor` | `403` · `SELF_APPROVAL_FORBIDDEN` | Không mutate DB; 0 call sang S02 | `ManagerEligibilityGuardTest`, `ManagerDecisionApiIntegrationTest` |
| **C4** | Manager là Staff từng thực hiện Minor Edit (`LIV-149`, bản ghi `revision_no = 2` trong `content_revisions`) | `FinalApprovalEditorGuard.requireNotEditor` | `403` · `SELF_APPROVAL_FORBIDDEN` | Không mutate DB; 0 call sang S02 | `ManagerDecisionApiIntegrationTest` |
| **C5** | Manager độc lập nhưng version có `creator_actor_ref` dạng legacy không phải UUID (vd: `"legacy-system-actor"`) | `ManagerEligibilityGuard` bỏ qua parse không phải UUID và kiểm tiếp `initiatedBy` + `content_revisions` | Cho qua guard (tiếp tục luồng hợp lệ) | Không chặn nhầm dữ liệu legacy | `ManagerEligibilityGuardTest` |

---

### Nhóm D — API-124: Kiểm tra tính hiện hành của Source (S02 `API-070` / D2)

| Mã | Trường hợp / Điều kiện | Cơ chế bảo mật / Guard chặn | HTTP Status & Wire Code | Kết quả DB & Headers | Test kiểm chứng |
|---|---|---|---|---|---|
| **D1** | `FINAL_APPROVE` khi S02 trả về `validatedHeadSha` khác `version.sourceSha` (source đã drift) | `SourceReviewGuard` → `SourceReviewValidation.requireMatches` → `SourceChangedException` | `409` · `SOURCE_CHANGED_REVALIDATION_REQUIRED` | Không mutate DB | `ManagerDecisionApiIntegrationTest` |
| **D2** | `FINAL_APPROVE` khi S02 unavailable/timeout, trả `null`, hết hạn (`expiresAt <= now`), `checkedAt > now`, hoặc lệch `targetKind`/`targetRef`/`configRevision`/`versionRevision` | `SourceReviewGuard` + `SourceReviewValidation.requireMatches` (cả Phase 4 & Phase 5) | `503` · `SOURCE_VALIDATION_UNAVAILABLE` | Không mutate DB; không rò URL/body S02 | `ManagerDecisionApiIntegrationTest` |
| **D3** | `FINAL_APPROVE` trên version có `repositoryConnectionId != null` nhưng `source_sha` rỗng/null | `ManagerDecisionPolicy` → `SourceEvidenceInsufficientException` (Phase 3) | `422` · `SOURCE_EVIDENCE_INSUFFICIENT` | Không gọi S02; không mutate DB | `ManagerDecisionPolicyTest` |
| **D4** | `RETURN_TO_STAFF`, `RETURN_TO_DEVELOPER`, `REJECT` khi `source_sha` rỗng, S02 stale SHA hoặc S02 down | **D2:** bỏ qua `SourceReviewGuard` và bỏ qua ràng buộc `sourceSha` cho nhánh không phê duyệt | `200 OK` · `MANAGER_DECISION_RECORDED` | Chuyển trạng thái bình thường; 0 call S02 | `ManagerDecisionPolicyTest`, `ManagerDecisionApiIntegrationTest` |

---

### Nhóm E — API-124: State Machine, Payload Validation & HTTP Transport

| Mã | Trường hợp / Điều kiện | Cơ chế bảo mật / Guard chặn | HTTP Status & Wire Code | Kết quả DB & Headers | Test kiểm chứng |
|---|---|---|---|---|---|
| **E1** | Version đang ở `DRAFT`, `IN_REVIEW/STAFF_REVIEW`, `IN_REVIEW/NULL`, `APPROVED`, `REJECTED`, `PUBLISHED`, `NEEDS_REVALIDATION`, hoặc `SUPERSEDED` | `ManagerDecisionPolicy` + `DocumentVersionRepository.updateManagerDecision` | `409` · `STATE_TRANSITION_FORBIDDEN` | Không mutate DB | `ManagerDecisionPolicyTest`, `ManagerDecisionApiIntegrationTest` |
| **E2** | `RETURN_TO_STAFF`, `RETURN_TO_DEVELOPER`, hoặc `REJECT` thiếu `reason` hoặc `reason` chỉ chứa khoảng trắng | `ManagerDecisionPolicy` → `ManagerDecisionException.reasonRequired()` | `422` · `RETURN_REASON_REQUIRED` | Không mutate DB | `ManagerDecisionPolicyTest`, `ManagerDecisionApiIntegrationTest` |
| **E3** | `evidenceRefs` chứa UUID không tồn tại hoặc thuộc version/tenant khác | `DocumentVersionRepository.hasEvidence(tenantId, versionId, refs)` → `ReviewEvidenceInvalidException` | `422` · `REVIEW_EVIDENCE_INVALID` | Không mutate DB | `ManagerDecisionApiIntegrationTest` |
| **E4** | `evidenceRefs` chứa phần tử trùng lặp | `@UniqueEvidenceRefs` + `ManagerDecisionCommand` → `ReviewExceptionHandler` → `DuplicateReviewEvidenceException` | `422` · `DUPLICATE_EVIDENCE` | Không mutate DB | `ManagerDecisionApiIntegrationTest` |
| **E5** | `evidenceRefs` vượt quá 100 phần tử | `@Size(max = 100)` + `ManagerDecisionCommand` → `ReviewEvidenceLimitExceededException` | `422` · `EVIDENCE_LIMIT_EXCEEDED` | Không mutate DB | `ManagerDecisionApiIntegrationTest` |
| **E6** | JSON có field lạ (`additionalProperties`), enum sai (vd: `RETURN_STAFF` cũ), `decision: null`, hoặc `versionId` path không phải UUID | Jackson `fail-on-unknown-properties: true`, Bean Validation, `ReviewExceptionHandler.invalid()` | `400` · `INVALID_REQUEST` | Không mutate DB | `ManagerDecisionApiIntegrationTest` |
| **E7** | Sai HTTP method (`GET` vào `/manager-decisions`), `Accept: application/xml`, hoặc `Content-Type: text/plain` | Spring MVC + `ReviewExceptionHandler.transport()` | `405` `METHOD_NOT_ALLOWED` (+ `Allow`) · `406` `NOT_ACCEPTABLE` · `415` `UNSUPPORTED_MEDIA_TYPE` | Không mutate DB | `ManagerDecisionApiIntegrationTest` |

---

### Nhóm F — API-124: Concurrency (`If-Match`), Race Conditions, Idempotency & Restart

| Mã | Trường hợp / Điều kiện | Cơ chế bảo mật / Guard chặn | HTTP Status & Wire Code | Kết quả DB & Headers | Test kiểm chứng |
|---|---|---|---|---|---|
| **F1** | Thiếu hoặc rỗng header `If-Match` | `VersionEtags.require` | `428` · `PRECONDITION_REQUIRED` | Không mutate DB | `ManagerDecisionConcurrencyIdempotencyIntegrationTest` |
| **F2** | `If-Match` sai format hoặc dùng weak ETag (`W/"..."`) | `VersionEtags.require` (strict strong ETag regex) | `400` · `INVALID_IF_MATCH` | Không mutate DB | `ManagerDecisionConcurrencyIdempotencyIntegrationTest` |
| **F3** | `If-Match` hợp lệ cú pháp nhưng sai `versionId` hoặc `revision` cũ hơn DB (khi dùng `Idempotency-Key` mới) | `VersionEtags.require` / `requireNewDecision` (`before.revision() != expectedRevision`) | `412` · `REVISION_CONFLICT` | Không mutate DB | `ManagerDecisionConcurrencyIdempotencyIntegrationTest` |
| **F4** | Thiếu, rỗng, chứa khoảng trắng, hoặc dài > 128 ký tự ở `Idempotency-Key` | `@NotNull @Pattern("^[A-Za-z0-9._:-]{1,128}$")` + service check | `400` · `INVALID_REQUEST` | Không mutate DB | `ManagerDecisionConcurrencyIdempotencyIntegrationTest` |
| **F5** | **Exact Idempotency Replay:** trùng `(tenant, version, actor, key)` + trùng `(expectedRevision, decision, reason, evidenceRefs)` — kể cả sau khi version đã chuyển state/revision khác hoặc sau restart app | `DocumentApprovalDecisionServiceImpl.replay()` đọc `response_snapshot` trong Phase 3 (trước kiểm tra revision/state/S02) | `200 OK` · Trả nguyên JSON body & `ETag` ban đầu | 0 call S02; không thêm row mới ở `approval_decisions` hay `document_audits` | `ManagerDecisionConcurrencyIdempotencyIntegrationTest`, `ManagerDecisionRestartIntegrationTest` |
| **F6** | **Exact Replay khi quyền đã bị thu hồi** (`API-039` trả `DENY`) | Phase 2 gọi S01 `API-039` chạy **trước** Phase 3 replay | `403` · `APPROVAL_FORBIDDEN` | Không trả snapshot đã lưu cho user đã mất quyền | `ManagerDecisionConcurrencyIdempotencyIntegrationTest` |
| **F7** | **Idempotency Conflict:** trùng `(tenant, version, actor, key)` nhưng khác `decision`, khác `reason`, khác thứ tự/phần tử `evidenceRefs`, hoặc khác `If-Match` (`expectedRevision`) | `DocumentApprovalDecisionServiceImpl.replay()` → `ReviewIdempotencyConflictException` | `409` · `IDEMPOTENCY_CONFLICT` | Không mutate DB | `ManagerDecisionConcurrencyIdempotencyIntegrationTest` |
| **F8** | Replay hợp lệ nhưng `response_snapshot` bị thiếu (`NULL`) hoặc hỏng | `ReviewReplaySnapshotUnavailableException` / `ReviewSnapshotSerializationException` | `409` · `REPLAY_SNAPSHOT_UNAVAILABLE` | Không mutate DB | `ManagerDecisionConcurrencyIdempotencyIntegrationTest` |
| **F9** | Version bị chỉnh sửa/di chuyển scope **trong lúc đang gọi HTTP S01/S02** | Phase 5 khóa row `FOR UPDATE OF v FOR SHARE OF d, c`, kiểm tra `authorization.appliesTo` & `before.equals(prepared)` & `@Version` | `412` · `REVISION_CONFLICT` | Rollback sạch; 0 decision/audit thừa | `ManagerDecisionConcurrencyIdempotencyIntegrationTest` |
| **F10** | **Race đa luồng với 2 `Idempotency-Key` khác nhau** cùng gọi `FINAL_APPROVE` trên 1 version | Row lock `FOR UPDATE` ở Phase 3/5 tuần tự hóa commit + `before.revision() != expectedRevision` / `PessimisticLockingFailureException` | Đúng 1 request `200`, request còn lại `412` `REVISION_CONFLICT` (hoặc `409` `CONCURRENT_REVIEW`) | DB có đúng 1 decision, 1 audit, `revision = n+1` | `ManagerDecisionConcurrencyIdempotencyIntegrationTest` |
| **F11** | **Race đa luồng với cùng 1 `Idempotency-Key` & payload** | Phase 3/5 `FOR UPDATE` + kiểm `replay()` lại ở Phase 5 trước khi insert | Cả hai `200` trả cùng body (hoặc 1 `200` + 1 `409 CONCURRENT_REVIEW`), không `500` | DB có đúng 1 decision, 1 audit, `revision = n+1` | `ManagerDecisionConcurrencyIdempotencyIntegrationTest` |

---

### Nhóm G — API-125: Approval History Read-Only, `DOCUMENT_SCOPE` & Pagination

| Mã | Trường hợp / Điều kiện | Cơ chế bảo mật / Guard chặn | HTTP Status & Wire Code | Kết quả DB & Headers | Test kiểm chứng |
|---|---|---|---|---|---|
| **G1** | Version hợp lệ nhưng chưa có quyết định Manager nào | `ApprovalHistoryServiceImpl` (`REPEATABLE_READ`) | `200 OK` · `APPROVAL_HISTORY_LOADED` | `items=[]`, `totalElements=0`, `totalPages=0`, kèm `currentState`/`currentReviewStage`/`currentRevision`; `Cache-Control: no-store`, **không `ETag`** | `ApprovalHistoryApiIntegrationTest` |
| **G2** | Version có nhiều quyết định Manager qua nhiều vòng (kể cả timestamp trùng nhau) | `HISTORY_SORT`: `roundNo ASC, decidedAt ASC, id ASC` + index `ix_approval_decisions_history` | `200 OK` · `APPROVAL_HISTORY_LOADED` | Thứ tự xác định tuyệt đối, phân trang `size=1` không trùng/mất phần tử; 0 call S01 `API-039` | `ApprovalHistoryApiIntegrationTest` |
| **G3** | Phân trang vượt quá `totalPages` (vd: `page=3&size=1` khi có 3 phần tử) | Spring Data `PageRequest` | `200 OK` · `APPROVAL_HISTORY_LOADED` | `items=[]`, `totalElements=3`, `totalPages=3` | `ApprovalHistoryApiIntegrationTest` |
| **G4** | Dữ liệu legacy pre-V10 (`resulting_state/stage/revision` = `NULL`, `evidence_refs = []`) | `ApprovalHistoryMapper` cho phép nullable trên `resulting_*` | `200 OK` · `APPROVAL_HISTORY_LOADED` | Render sạch với các trường `null` và `evidenceRefs: []` | `ApprovalHistoryMapperTest`, `ApprovalHistoryApiIntegrationTest` |
| **G5** | Quyền đọc **D4 (`DOCUMENT_SCOPE`):** `DEVELOPER`, `STAFF`, `MANAGER`, `TECHNICAL_LEAD` có `DOCUMENT_READ + WORKSPACE_VIEW` (kể cả version không gắn repo nếu đúng workspace) | `StaffReadAccessResolver` (`API-038`) + `DocumentReadPolicy.grants` + `DocumentReadPolicy.permits` | `200 OK` · `APPROVAL_HISTORY_LOADED` | Đọc thành công; không đòi hỏi role `MANAGER` hay `DOCUMENT_FINAL_APPROVE` | `ApprovalHistoryApiIntegrationTest` |
| **G6** | Thiếu một trong hai permission `DOCUMENT_READ` hoặc `WORKSPACE_VIEW` ở mọi grant | `DocumentReadPolicy.grants(actor).isEmpty()` → `InsufficientReviewScopeException` + `ApprovalHistoryExceptionHandler` | `403` · `REVIEW_FORBIDDEN` | Detail trả `"Document read access to this resource is required."` (không lộ chữ `"staff"`); không chạm DB | `ApprovalHistoryApiIntegrationTest` |
| **G7** | Version không tồn tại, **khác tenant**, **khác workspace**, hoặc **khác repository** | `setTenant` + RLS + `DocumentReadPolicy.permits(...)` | `404` · `DOCUMENT_VERSION_NOT_FOUND` | Trả cùng một mã `404` cho cả 4 trường hợp để chống enumeration | `ApprovalHistoryApiIntegrationTest` |
| **G8** | Thiếu/sai JWT (401), S01 `API-038` lỗi/malformed/trùng grant workspace (503/401/403) | `ReviewSecurityConfiguration` + `S01AccessContextClient` + `StaffReadAccessResolver` | `401` `UNAUTHENTICATED` / `403` `REVIEW_FORBIDDEN` / `503` `AUTHORIZATION_UNAVAILABLE` | Fail-closed, không chạm DB | `ApprovalHistoryApiIntegrationTest` |
| **G9** | Query BVA: `page=-1`, `size=0`, `size=101`, `page*size > Integer.MAX_VALUE`, `size=abc`, `page=`, `page=0&page=1`, param lạ `?foo=bar` / `?sort=DESC`, `versionId` sai UUID | `ApprovalHistoryController` parameter allowlist + `ApprovalHistoryServiceImpl` bounds check | `400` · `INVALID_REQUEST` | Không chạm DB | `ApprovalHistoryApiIntegrationTest` |
| **G10** | Sai HTTP method (`POST` vào `/approval-history`) hoặc `Accept: application/xml` | `ReviewExceptionHandler.transport()` | `405` `METHOD_NOT_ALLOWED` (+ `Allow`) · `406` `NOT_ACCEPTABLE` | Không chạm DB | `ApprovalHistoryApiIntegrationTest` |
| **G11** | Đổi tenant liên tiếp trên pool size = 1; lock bảng `approval_decisions` gây timeout DB; sau đó đọc lại; khởi động lại app | Transaction-local `set_config(..., true)`, `statement_timeout`, `ApprovalHistoryExceptionHandler` (`DataAccessException`) | `500` `PERSISTENCE_ERROR` (khi timeout), sau đó `200 OK` | Không rò `SELECT`, `statement timeout`, `tenant_id`, tên bảng; RLS không rò qua pool reuse; kết quả trước/sau restart giống hệt; **DB bất biến 100%** | `ApprovalHistoryApiIntegrationTest`, `ApprovalHistoryRestartIntegrationTest` |

---

### Nhóm H — Database & Flyway `V10`: Ràng buộc Schema, RLS & Append-Only

| Mã | Trường hợp / Điều kiện | Cơ chế bảo mật / Guard chặn | Kết quả | Test kiểm chứng |
|---|---|---|---|---|
| **H1** | Upgrade từ DB đã có dữ liệu `V1–V9` (kèm legacy row ở `approval_decisions`) lên `V10` | Flyway `V10` cộng thêm cột nullable + default `'[]'::JSONB`, không sửa `V1–V9` | Migrate sạch, giữ nguyên row cũ, tạo index `ix_approval_decisions_history` | `ApprovalMigrationIntegrationTest`, `ReviewMigrationIntegrationTest` |
| **H2** | Insert bản ghi `approval_decisions` sai cặp `(decision, resulting_state, resulting_stage)`, sai `resulting_revision != expected_revision + 1`, âm `expected_revision`, blank `idempotency_key`, hoặc sai kiểu JSONB (`evidence_refs` không phải array / `response_snapshot` không phải object) | `ck_approval_decisions_result`, `ck_approval_decisions_evidence`, `ck_approval_response_snapshot` | PostgreSQL từ chối (`SQLException`) | `ApprovalMigrationIntegrationTest` |
| **H3** | Insert trùng `(tenant_id, document_version_id, approver_identity_id, idempotency_key)` hoặc trùng `(tenant_id, document_version_id, resulting_revision)` | `uq_approval_decisions_request`, `uq_approval_decisions_revision` | PostgreSQL từ chối (`SQLException`) | `ApprovalMigrationIntegrationTest` |
| **H4** | Runtime role `ld_s04_app` truy vấn khi chưa set `app.tenant_id`, truy vấn hoặc insert cross-tenant | RLS policy `approval_decisions_tenant_isolation` | Trả 0 dòng khi chưa set hoặc khác tenant; từ chối insert khác tenant | `ApprovalMigrationIntegrationTest` |
| **H5** | Runtime role `ld_s04_app` thực hiện `UPDATE` hoặc `DELETE` trên `document.approval_decisions` | `REVOKE ALL` mặc định + chỉ cấp `GRANT SELECT, INSERT` (từ `V1`, giữ nguyên ở `V10`) | PostgreSQL từ chối `permission denied` (bất biến append-only) | `ApprovalMigrationIntegrationTest` |

---

## 4. Lưu ý phạm vi kiểm chứng
- Toàn bộ **348/348 tests** (bao gồm **35 tests mới** cho các nhóm A–H ở trên) đã chạy **PASS** trên **PostgreSQL 17 Testcontainers thật** với Flyway `V1→V10`, Hikari pool thật và RLS thật; phần upstream S01/S02/JWKS trong Maven suite dùng test stub (`ReviewAuthorityTestServer`, `ReviewSourceValidationTestConfiguration`).
- **Real Stack E2E** (S01 + S02 + API Gateway + S04 thật qua Newman collection [liv180-manager-approval-history.postman_collection.json](file:///c:/Users/admin/Documents/LivingDocs/LivingDocs/tests/postman/liv180-manager-approval-history.postman_collection.json)) hiện ở trạng thái **NOT RUN** tại local và cần chạy để nghiệm thu Golden Flow đầu-cuối.
