# LIV-API-124 / LIV-API-125 — Manager Final Approval & Approval History (S04)

- **Service:** S04 Document Governance (`backend/document-governance-service`)
- **Nhánh:** `feature/LIV-API-124-125-manager-approval`, base `feature/LIV-118-s04-review-state-persistence`
- **Trạng thái:** Code và contract đã hoàn tất theo brief. **Maven build, unit test và Newman chưa được chạy** trong môi trường này (Maven Central và npm registry không truy cập được). Mọi con số "PASS" trong báo cáo này đều **chưa được xác minh**; xem mục 7.

> Lưu ý về nhánh gốc: brief ghi `develop` đã có S04 review code (PR #31). Tại thời điểm làm việc, `develop` chưa có code review S04, nên công việc được xây trên `feature/LIV-118` theo thiết kế đã duyệt.

---

## 1. Business Overview

### 1.1 Vai trò của Manager Final Approval trong E2E Flow 1

Trong luồng Flow 1, một document version đi qua hai chốt kiểm soát liên tiếp:

1. **Staff Review** (`ReviewStage.STAFF_REVIEW`): Staff kiểm tra nội dung và PASS hoặc trả về.
2. **Manager Approval** (`ReviewStage.MANAGER_APPROVAL`): sau khi Staff PASS, version nằm ở `IN_REVIEW/MANAGER_APPROVAL`. Manager ra quyết định cuối cùng.

API-124 là điểm ra quyết định của Manager. API-125 cho phép xem lại toàn bộ lịch sử quyết định của một version để phục vụ truy vết và kiểm toán.

Điểm quan trọng: `FINAL_APPROVE` chỉ chuyển version sang `APPROVED`. **Hệ thống không tự publish.** Việc publish là bước riêng.

### 1.2 Ý nghĩa từng quyết định

| Quyết định | Trạng thái đích | Lý do bắt buộc | Có phát outbox `CandidateLifecycleOutcome` |
|---|---|---|---|
| `FINAL_APPROVE` | `APPROVED` (stage = NULL) | Không | Không |
| `RETURN_TO_STAFF` | `IN_REVIEW` / `STAFF_REVIEW` | Có (`RETURN_REASON_REQUIRED`) | Có |
| `RETURN_TO_DEVELOPER` | `DRAFT` (stage = NULL) | Có | Có |
| `REJECT` | `REJECTED` (stage = NULL) | Có | Có |

`RETURN_TO_STAFF` mở lại Staff Review, nên cần một Staff PASS mới trước khi Manager duyệt lại. Đây là đề xuất của nhóm thiết kế, chưa được team lead xác nhận (xem mục 8).

### 1.3 Vì sao cần các chốt chặn

- **Fresh Authorization qua S01 (API-039):** quyền Manager phải được kiểm tra tại thời điểm quyết định, không tin vào token cũ. Lỗi hoặc timeout của S01 dẫn tới **fail-closed** (`503`). Quyền bị thu hồi dẫn tới `403 PERMISSION_REVOKED`.
- **No self-approval:** người đã tạo hoặc chỉnh sửa version không được tự duyệt (`403 SELF_APPROVAL_FORBIDDEN`). Được kiểm tra hai lần: ở bước preflight và trong transaction ghi.
- **Source Guard qua S02 (API-070):** trước `FINAL_APPROVE`, SHA nguồn và cấu hình phải khớp với lúc Staff PASS. Nếu nguồn đã đổi, version phải được revalidate.
- **ETag concurrency:** `If-Match` bắt buộc, dạng `"<versionUUID>:revision-N"`. Ngăn hai Manager cùng quyết định trên một trạng thái cũ.
- **Idempotency-Key:** một request gửi lại không tạo bản ghi trùng. Cùng key khác payload bị từ chối.
- **Audit và Outbox trong cùng transaction:** không có trạng thái "đã quyết định nhưng không có sự kiện" hoặc ngược lại.

---

## 2. High-Level Design (HLD)

```mermaid
flowchart LR
    FE[Manager UI] -->|HTTPS + JWT| GW[API Gateway]
    GW -->|JWT| S04[S04 Document Governance]

    S04 -->|API-038 access-context<br/>API-125 + API-124 scope| S01[S01 Identity & Authorization]
    S04 -->|API-039 evaluate<br/>DOCUMENT_FINAL_APPROVE<br/>fail-closed| S01
    S04 -->|API-070 source/validate<br/>service token, fail-closed| S02[S02 Repository / Source]

    S04 -->|1 local transaction| PG[(PostgreSQL schema document<br/>document_versions, approval_decisions,<br/>document_audits, outbox_events)]
    PG -. relay (chưa có) .-> K[[Kafka topic<br/>CandidateLifecycleOutcome]]
    K --> S03[S03 Intelligence]
```

Ranh giới dữ liệu:

- **S04 sở hữu:** trạng thái version, revision, decision, audit, outbox. Mọi ghi trạng thái nằm trong PostgreSQL local transaction của S04.
- **S01 sở hữu:** identity, role, grant, và kết quả authorization. S04 không lưu credential của user hay workload.
- **S02 sở hữu:** repository connection, SHA nguồn, và xác thực evidence. S04 chỉ lưu `source_evidence_ref` (`VARCHAR(128)`) và `response_snapshot`.
- **Kafka:** chưa có publisher hay relay trong nhánh này. Outbox row được ghi, nhưng chưa được đẩy ra Kafka (xem mục 8).

---

## 3. Sequence Diagrams

### 3.1 API-124 — nhánh thành công (`FINAL_APPROVE`, có repository)

```mermaid
sequenceDiagram
    autonumber
    actor M as Manager
    participant C as ManagerDecisionController
    participant SVC as DocumentApprovalServiceImpl
    participant S01 as S01 (API-038 / API-039)
    participant S02 as S02 (API-070)
    participant DB as PostgreSQL (tx)

    M->>C: POST /manager-decisions<br/>If-Match, Idempotency-Key, JWT
    C->>S01: API-038 resolveManager(jwt)<br/>MANAGER + DOCUMENT_FINAL_APPROVE
    S01-->>C: ActorContext
    C->>SVC: decide(versionId, command, rev, key, actor, token, corr)
    SVC->>DB: preflight (read-only): version, requireManagerScope,<br/>isSelfApprover, sourceBinding
    SVC->>S01: API-039 evaluate DOCUMENT_FINAL_APPROVE
    S01-->>SVC: ALLOW (authzRevision, decisionId)
    SVC->>S02: API-070 source/validate (bound SHA, configRevision)
    S02-->>SVC: SOURCE_VALIDATED (validationId, expiresAt)
    SVC->>SVC: requireMatches(SHA, expiry)
    SVC->>DB: BEGIN, SELECT ... FOR UPDATE
    SVC->>SVC: authz.appliesTo(FINAL_APPROVE), requireManagerScope,<br/>idempotency lookup, revision check,<br/>requireDecidable, self-approval recheck,<br/>requireMatches(now)
    SVC->>DB: applyApproval (conditional UPDATE, revision+1)
    SVC->>DB: INSERT approval_decisions (+response_snapshot)
    SVC->>DB: INSERT document_audits (MANAGER_FINAL_APPROVE)
    Note over SVC,DB: FINAL_APPROVE không ghi outbox
    SVC->>DB: COMMIT
    SVC-->>C: SuccessResponse(MANAGER_DECISION_RECORDED, ReviewResponse)
    C-->>M: 200 + ETag "<versionId>:revision-N+1"
```

### 3.2 API-124 — nhánh chặn lỗi guard

```mermaid
sequenceDiagram
    autonumber
    actor M as Manager
    participant C as Controller
    participant SVC as DocumentApprovalServiceImpl
    participant S01 as S01
    participant S02 as S02
    participant DB as PostgreSQL

    M->>C: POST (thiếu If-Match)
    C-->>M: 428 PRECONDITION_REQUIRED
    M->>C: POST (If-Match sai định dạng)
    C-->>M: 400 INVALID_IF_MATCH
    M->>C: POST (không có JWT)
    C-->>M: 401 UNAUTHENTICATED
    M->>C: POST (self-approval)
    C->>SVC: decide
    SVC-->>M: 403 SELF_APPROVAL_FORBIDDEN (preflight, không ghi gì)
    M->>C: POST (Idempotency-Key trùng, payload khác)
    SVC->>DB: idempotency lookup
    SVC-->>M: 409 IDEMPOTENCY_CONFLICT
    M->>C: POST (If-Match cũ)
    SVC->>S01: API-039 evaluate
    alt S01 DENY (approval)
        S01-->>SVC: DENY
        SVC-->>M: 403 PERMISSION_REVOKED
    else S01 timeout/lỗi
        S01-->>SVC: lỗi
        SVC-->>M: 503 AUTHORIZATION_UNAVAILABLE (fail-closed)
    end
    SVC->>S02: API-070 source/validate
    alt S02 báo SHA đổi hoặc thiếu evidence
        S02-->>SVC: lỗi nguồn
        SVC-->>M: 422 SOURCE_EVIDENCE_INSUFFICIENT / 409 SOURCE_CHANGED_REVALIDATION_REQUIRED
    else S02 không khả dụng
        S02-->>SVC: lỗi
        SVC-->>M: 503 SOURCE_VALIDATION_UNAVAILABLE
    end
    SVC->>DB: BEGIN, FOR UPDATE
    alt revision cũ
        SVC-->>M: 412 REVISION_CONFLICT
    else state không phải IN_REVIEW/MANAGER_APPROVAL
        SVC-->>M: 409 STATE_TRANSITION_FORBIDDEN
    else RETURN/REJECT thiếu reason
        SVC-->>M: 422 RETURN_REASON_REQUIRED
    end
    SVC->>DB: ROLLBACK (không có decision, audit, outbox)
```

### 3.3 API-125 — approval history

```mermaid
sequenceDiagram
    autonumber
    actor U as Manager / Staff
    participant C as ApprovalHistoryController
    participant S01 as S01 (API-038)
    participant SVC as DocumentApprovalServiceImpl
    participant DB as PostgreSQL

    U->>C: GET /approval-history?page&size, JWT
    C->>S01: API-038 resolveDocumentScope(jwt)<br/>KHÔNG gọi API-039
    alt S01 không khả dụng
        S01-->>C: lỗi
        C-->>U: 503 AUTHORIZATION_UNAVAILABLE
    end
    S01-->>C: ActorContext
    C->>SVC: history(versionId, page, size, actor)
    SVC->>SVC: validate page >= 0, 1 <= size <= 100
    alt size/page không hợp lệ
        SVC-->>U: 400 INVALID_REQUEST
    end
    SVC->>DB: read-only: find version
    alt không tồn tại hoặc ngoài scope (covers)
        SVC-->>U: 404 DOCUMENT_VERSION_NOT_FOUND
    end
    SVC->>DB: page approval_decisions ORDER BY decided_at DESC, id DESC
    SVC-->>C: ApprovalHistoryView
    C-->>U: 200 + ETag "<versionId>:history-revision-R-page-P-size-S"
```

---

## 4. Contract, Error Mapping và Bằng chứng kiểm thử

### 4.1 Contract tóm tắt

| API | Method & path | Input | Output thành công | Lỗi |
|---|---|---|---|---|
| API-124 | `POST /api/v1/document-versions/{versionId}/manager-decisions` | `If-Match` (bắt buộc), `Idempotency-Key` (bắt buộc, `[A-Za-z0-9._:-]{1,128}`), body `ManagerDecisionRequest` {`decision`, `reason`≤2000, `sourceEvidenceRef`} | 200 `SuccessResponse<ReviewResponse>` + `ETag` mới | 400, 401, 403, 404, 409, 412, 422, 428, 500, 503 |
| API-125 | `GET /api/v1/document-versions/{versionId}/approval-history?page&size` | `page` ≥ 0 (mặc định 0), `size` 1–100 (mặc định 20) | 200 `ApprovalHistoryView` + `ETag` | 400, 401, 403, 404, 500, 503 |

### 4.2 Error mapping (theo `ReviewErrorCode`)

| Điều kiện | Code | HTTP | Ghi chú |
|---|---|---|---|
| Thiếu `If-Match` | `PRECONDITION_REQUIRED` | 428 | |
| `If-Match` sai định dạng | `INVALID_IF_MATCH` | 400 | |
| `If-Match` cũ (revision không khớp) | `REVISION_CONFLICT` | 412 | |
| Thiếu/sai `Idempotency-Key`, `size` ngoài khoảng, `reason` quá dài, `sourceEvidenceRef` sai định dạng | `INVALID_REQUEST` | 400 | |
| Không có/không hợp lệ JWT | `UNAUTHENTICATED` | 401 | |
| Không có quyền MANAGER/DOCUMENT_FINAL_APPROVE hoặc ngoài workspace/repo | `FORBIDDEN_SCOPE` | 403 | |
| Self-approval | `SELF_APPROVAL_FORBIDDEN` | 403 | Preflight và kiểm tra lại trong tx |
| S01 DENY khi approve | `PERMISSION_REVOKED` | 403 | |
| S01 timeout/lỗi | `AUTHORIZATION_UNAVAILABLE` | 503 | Fail-closed |
| Version không tồn tại hoặc ngoài scope | `DOCUMENT_VERSION_NOT_FOUND` | 404 | |
| Sai state | `STATE_TRANSITION_FORBIDDEN` | 409 | |
| Cùng key khác payload | `IDEMPOTENCY_CONFLICT` | 409 | |
| Replay snapshot không đọc được | `REPLAY_SNAPSHOT_UNAVAILABLE` | 409 | |
| Nguồn đã đổi | `SOURCE_CHANGED_REVALIDATION_REQUIRED` | 409 | Brief ghi 422; code và test hiện có ghi 409 (xem mục 8) |
| Thiếu evidence nguồn | `SOURCE_EVIDENCE_INSUFFICIENT` | 422 | |
| S02 không khả dụng | `SOURCE_VALIDATION_UNAVAILABLE` | 503 | Fail-closed |
| Thiếu lý do RETURN/REJECT | `RETURN_REASON_REQUIRED` | 422 | |
| Không có approver hợp lệ | `NO_ELIGIBLE_APPROVER` | 409 | Mã đã định nghĩa, **chưa có đường kích hoạt** |
| Lỗi ghi DB | `PERSISTENCE_ERROR` | 500 | |

Mọi lỗi trả `application/problem+json` theo RFC 9457 với `type`, `title`, `status`, `detail`, `instance`, `code`, `correlationId`. Schema `Problem` và `ReviewProblem` đã liệt kê đủ bốn mã mới (`FORBIDDEN_SCOPE`, `SELF_APPROVAL_FORBIDDEN`, `PERMISSION_REVOKED`, `NO_ELIGIBLE_APPROVER`).

### 4.3 Bằng chứng kiểm thử

| Hạng mục | Nội dung | Trạng thái |
|---|---|---|
| Parse và resolve project symbol (`javac -proc:none -XDshould-stop.at=ATTR`) trên 29 file Java main đã đổi | Không có lỗi cú pháp; lỗi còn lại chỉ là symbol thư viện bên thứ ba (Lombok, Spring, Jackson, JPA, Swagger, JWT) vì không có jar | **Đã chạy** (một phần) |
| Parse và resolve project symbol trên 3 file unit test mới | Không có lỗi cú pháp hay symbol dự án; lỗi duy nhất là thiếu JUnit/AssertJ | **Đã chạy** (một phần) |
| `mvn test` (unit + integration hiện có) | Không chạy được: Maven Central trả 403 | **Chưa chạy** |
| Unit test mới (3 file, xem 4.4) | Viết theo JUnit 5 + AssertJ, khớp `ReviewTransitionPolicyTest` | **Chưa chạy. Không xác nhận 100% PASS** |
| Postman JSON | `python -m json.tool` hợp lệ; 15 script `pm.test` kiểm tra cú pháp bằng `node --check` | **Cú pháp đã kiểm tra** |
| Newman CLI | `npm view newman` lỗi do proxy npm; không cài được | **Chưa chạy** |
| OpenAPI YAML | Parse thành công; kiểm tra không có key trùng | **Đã kiểm tra** |

**Lưu ý:** không có kết quả test nào trong báo cáo này được tạo ra từ một lần chạy thật. Không dùng "100% PASS" cho đến khi `mvn test` và Newman được chạy trên máy có đủ quyền truy cập.

### 4.4 Unit test đã viết

| File | Phạm vi | Số ca chính |
|---|---|---|
| `src/test/java/com/livingdocs/document/ManagerDecisionCommandTest.java` | Chuẩn hoá `reason` (blank→null, strip), `sourceEvidenceRef` (regex, 128 ký tự), giới hạn 2000 ký tự, decision null | 7 @Test, 2 @ParameterizedTest |
| `src/test/java/com/livingdocs/document/ManagerTransitionPolicyTest.java` | Bảng target 4 quyết định; guard state IN_REVIEW/MANAGER_APPROVAL; RETURN_REASON_REQUIRED | 7 @Test, 3 @ParameterizedTest |
| `src/test/java/com/livingdocs/document/ManagerDecisionModelTest.java` | `DocumentVersion.transitioned` (revision +1, không mutate); `ReviewAuthorizationDecision.appliesTo` (action, tenant, workspace, repo, repo-less) | 9 @Test |

**Chưa có unit test** cho các phần sau, cần bổ sung trước khi merge:

- `DocumentApprovalServiceImpl` (happy path và các nhánh lỗi). Cần mock repository, S01 và S02 client, `JsonMapper`.
- `ActorContext.requireManagerScope` và `covers`.
- `ApprovalHistoryView.of`.
- Controller test (`ManagerDecisionController`, `ApprovalHistoryController`).
- Integration test với Testcontainers cho V5 và RLS của `outbox_events`.

### 4.5 Postman / Newman

| File | Mục đích |
|---|---|
| `tests/postman/liv-api-124-125.postman_collection.json` | 14 request trong 3 folder: happy path (A1–A3), guard failure (B1–B9), query guard (C1–C2). Mỗi request có `pm.test` |
| `tests/postman/liv-api-124-125.local.postman_environment.json` | Biến môi trường, giá trị để trống. **Không commit token** |
| `scripts/run_liv_api_124_125_newman.sh` | Chạy Newman CLI, xuất JUnit XML |

---

## 5. Danh sách file

### 5.1 Đã tạo

Tất cả đường dẫn tương đối từ `backend/document-governance-service/src/main/java/com/livingdocs/document/` trừ khi ghi rõ.

- `client/S01ApprovalAuthorizationClient.java`
- `client/S02SourceValidationClient.java`
- `controller/ApprovalHistoryController.java`
- `controller/ManagerDecisionController.java`
- `dto/request/ManagerDecisionRequest.java`
- `dto/response/ApprovalHistoryView.java`
- `entity/ApprovalDecisionEntity.java`
- `entity/OutboxEventEntity.java`
- `exception/ApprovalTransitionForbiddenException.java`
- `exception/InsufficientApprovalScopeException.java`
- `exception/PermissionRevokedException.java`
- `exception/SelfApprovalForbiddenException.java`
- `model/ManagerDecision.java`
- `model/ManagerDecisionCommand.java`
- `model/ManagerTransitionPolicy.java`
- `repository/ApprovalAttributionRepository.java`
- `repository/ApprovalDecisionJpaRepository.java`
- `repository/ApprovalDecisionRepository.java`
- `repository/OutboxEventJpaRepository.java`
- `service/DocumentApprovalService.java`
- `service/impl/DocumentApprovalServiceImpl.java`
- `src/main/resources/db/migration/V5__manager_approval_and_outbox.sql`
- `src/test/java/com/livingdocs/document/ManagerDecisionCommandTest.java`
- `src/test/java/com/livingdocs/document/ManagerDecisionModelTest.java`
- `src/test/java/com/livingdocs/document/ManagerTransitionPolicyTest.java`
- `tests/postman/liv-api-124-125.postman_collection.json`
- `tests/postman/liv-api-124-125.local.postman_environment.json`
- `scripts/run_liv_api_124_125_newman.sh`
- `docs/implementation/LIV-API-124-125-manager-approval.md` (file này)

### 5.2 Đã sửa

- `client/S01FreshReviewAuthorizationClient.java` (thêm action FINAL_APPROVE)
- `dto/response/ReviewProblem.java` (thêm 4 mã mới)
- `exception/ReviewErrorCode.java` (thêm 4 mã mới)
- `model/DocumentVersion.java` (`transitioned`)
- `model/ReviewAuthorizationDecision.java` (`appliesTo(version, action)`)
- `model/SuccessCode.java` (`MANAGER_DECISION_RECORDED`)
- `repository/DocumentVersionRepository.java` (`applyApproval`)
- `security/ActorContext.java` (`requireManagerScope`, `covers`)
- `src/main/resources/application.yaml` (springdoc paths, `livingdocs.approval.*`)
- `contracts/openapi/s04-document.yaml` (xem mục 6)

---

## 6. OpenAPI

`contracts/openapi/s04-document.yaml` đã được đồng bộ với implementation:

- API-124 và API-125 chuyển từ `PLANNED`/`CANDIDATE` sang `IMPLEMENTED`.
- `ManagerDecisionRequest`: enum `FINAL_APPROVE`, `RETURN_TO_STAFF`, `RETURN_TO_DEVELOPER`, `REJECT`; `additionalProperties: false`; `reason` tối đa 2000; `sourceEvidenceRef` theo regex. Đã bỏ `RETURN_STAFF`, `RETURN_DEV` và `evidenceRefs`.
- Thêm schema `ManagerDecisionSuccess`, `ReviewResponse`, `SourceBindingView`, `ApprovalHistoryView`, `ApprovalDecisionItem`.
- Thêm `components.parameters` (`VersionId`, `IfMatch`, `IdempotencyKey`, `CorrelationId`) và `components.headers` (`ETag`, `XCorrelationId`).
- Mỗi status code lỗi trỏ về `components.responses.Problem` (`application/problem+json`).

Springdoc annotations trong `ManagerDecisionController` và `ApprovalHistoryController` đã khai báo cùng tập status code. Chưa kiểm chứng được việc hai nguồn khớp nhau khi generate, vì không build được.

Contract `s04-document-review.yaml` vẫn còn giá trị cũ. Chưa đồng bộ trong nhánh này.

---

## 7. Hướng dẫn chạy

### 7.1 Unit test

Yêu cầu: JDK 21, Maven, truy cập được Maven Central.

```bash
cd backend/document-governance-service
mvn -q test -Dtest='Manager*Test'          # chạy 3 file unit test mới
mvn test                                   # toàn bộ unit và integration của S04
```

Integration test dùng Testcontainers, cần Docker daemon.

### 7.2 Newman

Yêu cầu: Node.js 18 trở lên, S04 đang chạy, S01 (API-038, API-039) và S02 (API-070) truy cập được.

1. Sao chép `tests/postman/liv-api-124-125.local.postman_environment.json` ra ngoài repo, điền `versionId`, `rejectVersionId`, `managerToken`, `creatorToken`, `ifMatch`, `staleEtag`, `rejectIfMatch`, `revision`. Không commit file này.
2. Chạy:

```bash
ENV_FILE=/đường/dẫn/ngoài/repo/env.postman_environment.json \
  scripts/run_liv_api_124_125_newman.sh
```

Báo cáo JUnit nằm tại `target/newman/liv-api-124-125.junit.xml`. Script ghim `newman@6.2.1`; có thể đổi qua biến `NEWMAN_VERSION`. Phiên bản này chưa được xác nhận trong môi trường làm việc.

Thứ tự folder có ý nghĩa: folder 01 đổi trạng thái version từ `MANAGER_APPROVAL` sang `APPROVED`. Folder 02 và 03 dựa vào trạng thái đó (B5 cố ý kiểm tra sai state).

---

## 8. Open decisions (cần team lead xác nhận)

1. **`SOURCE_CHANGED_REVALIDATION_REQUIRED`: 409 hay 422.** Code và `SourceReviewGuardTest`/`ReviewApiIntegrationTest` hiện có đang kỳ vọng 409. Brief ghi 422. Hiện giữ 409.
2. **`FINAL_APPROVE` của version không có repository.** S01 yêu cầu `repositoryConnectionId`, nên nhánh này fail-closed. Bản thiết kế có test plan kỳ vọng 200 cho trường hợp này, test plan đó sai và cần sửa.
3. **Xác thực service-to-service với S02.** Scheme chưa được owner S02 xác nhận.
4. **`sourceEvidenceRef` (một chuỗi) hay `evidenceRefs` (mảng UUID).** Đang dùng một chuỗi theo `VARCHAR(128)`, khác với contract cũ.
5. **API-125 phụ thuộc S01 API-038.** Brief yêu cầu "S01 down không được chặn đọc", mâu thuẫn với phụ thuộc này. Cần owner S01 xác nhận.
6. **Chưa có Kafka publisher hoặc outbox relay.** Outbox được ghi trong transaction, nhưng chưa được đẩy ra `CandidateLifecycleOutcome`. Đây là việc riêng.
7. **`NO_ELIGIBLE_APPROVER` chưa có đường kích hoạt.** Mã đã định nghĩa; cần quyết định khi nào trả về.
8. **Đích của `RETURN_TO_STAFF` và `RETURN_TO_DEVELOPER`.** Đây là đề xuất của nhóm thiết kế, chưa được duyệt.
9. **Vị trí báo cáo.** Brief gợi ý `docs/reports`; repo đang dùng `docs/implementation`. Báo cáo đặt theo convention của repo.

---

## 9. Kết luận

Code nghiệp vụ, migration, contract OpenAPI, unit test (đã viết), Postman collection và script Newman đều đã có trong nhánh. Những gì đã được xác minh trong môi trường này: cú pháp Java, cú pháp JSON/YAML/JS/shell và symbol dự án. Những gì **chưa được xác minh**: biên dịch đầy đủ với Maven, chạy unit test và integration test, chạy Newman với S01/S02 thật. Trước khi merge vào `develop`, cần chạy `mvn test` và Newman trên môi trường có đủ quyền truy cập, và bổ sung unit test cho `DocumentApprovalServiceImpl` (mục 4.4).
