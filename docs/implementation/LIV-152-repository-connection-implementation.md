# LIV-152 — API-047 Connect GitHub Repository

Triển khai trên nhánh local `feature/LIV-152-s02-connect-github-repository` (code HEAD `0db8e3fc3471be383426b7b1e9f9b8cfa60e9f98`, tách từ `develop` `1693777`).
Phạm vi: **S02 API-047 — `POST /api/v1/workspaces/{workspaceId}/repository-connections`** (`backend/repository-integration-service`).
[Evidence JSON](LIV-152-test-evidence.json) · [OpenAPI S02](../../contracts/openapi/s02-repository.yaml) · [LIV-152 E2E Collection](../../tests/postman/liv152-repository-connection.postman_collection.json) · [Shared Flow 1 E2E Environment](../../tests/postman/flow1-e2e.postman_environment.json) · [Flow 1 Runner](../../tests/e2e/run_flow1_full_postman.py) · [Flow 1 Guide](S02/Flow1-Full-Postman-Guide.md).

---

## Hành vi nghiệp vụ & Kiến trúc (D01–D09)

1. **HTTP Boundary & Validation (`RepositoryConnectionRequestFilter`, `RepositoryConnectionController`, `RepositoryConnectRequest`, `RepositoryConnectionProblems`):**
   - Xác thực Bearer JWT người dùng (`urn:livingdocs:s01`, audience `livingdocs-api`, `sub` UUID), kiểm tra phương thức `POST`, UUID `workspaceId` trên path, từ chối mọi query parameter, kiểm tra `Content-Type: application/json`, `Accept: application/json`, và giới hạn body `<= 4096` byte.
   - `SourceHttpConfiguration` bật strict JSON (`FAIL_ON_UNKNOWN_PROPERTIES`, `FAIL_ON_TRAILING_TOKENS`, `STRICT_DUPLICATE_DETECTION`, chặn type coercion). Request chỉ nhận `{ authorizationContextId, installationId, installationPage, githubRepositoryId, repositoryPage }` — **không** nhận `repositoryFullName`, `defaultBranch`, `trackedBranch` hay metadata GitHub khác.
   - Thành công trả `SuccessResponse<RepositoryConnectionView>` kèm `Cache-Control: no-store` và `X-Correlation-ID`:
     - `201 Created` (`REPOSITORY_CONNECTION_CREATED`) khi tạo kết nối mới hoặc kích hoạt lại kết nối inactive cùng installation.
     - `200 OK` (`REPOSITORY_CONNECTION_REUSED`) khi kết nối `(tenantId, workspaceId, externalRepoId)` đã `ACTIVE` với cùng `installationId` (idempotent reuse).

2. **S01 Authority (`S01RepositoryConnectAuthorityClient`):**
   - Tái sử dụng User JWT đã verify để gọi S01 `API-038` (`GET /internal/v1/users/me/access-context`), lấy `tenantId` tác nghiệp và xác nhận Workspace nằm trong `workspaceGrants`. Thiếu hoặc `tenantId == null` -> `403 FORBIDDEN_SCOPE`.
   - Đổi workload secret của `s02` qua `/internal/v1/auth/service-tokens` lấy short-lived service JWT, rồi gọi S01 `API-039` (`POST /internal/v1/authorization/evaluate`) với action `REPOSITORY_CONNECT` scope Workspace (bỏ trống `repositoryConnectionId` vì resource chưa tồn tại). `DENY` -> `403 FORBIDDEN_SCOPE`; lỗi S01/mất đồng hồ/hết ngân sách -> fail-closed `503 AUTHORIZATION_SERVICE_UNAVAILABLE`.

3. **GitHub Evidence Verification (`GitHubRepositoryEvidenceVerifierImpl`, `GitHubAuthorizationClient`):**
   - Đọc `github_authorization_contexts` trong transaction `REQUIRES_NEW` ngắn (bật RLS `app.tenant_id`), kiểm tra ownership `(tenant_id, workspace_id, actor_identity_id)`, trạng thái `AUTHORIZATION_AUTHORIZED`, chưa consume, chưa hết hạn, và `configuration_version` khớp catalog GitHub App hiện tại.
   - Giải mã user access token (AES-GCM), đóng TX DB trước khi gọi GitHub HTTP.
   - Gọi discovery user installations trang `installationPage` và installation repositories trang `repositoryPage`; sau đó xin repo-scoped installation access token (`POST /app/installations/{id}/access_tokens` với `repository_ids`), kiểm tra đủ quyền `metadata: read`, `contents: write`, `pull_requests: write`, `checks: write`, kiểm tra installation không bị suspend, và đối chiếu `externalRepoId` nhận metadata chuẩn hóa (`repositoryFullName`, `defaultBranch`) từ GitHub.

4. **Atomic Persistence, Race-Safe Idempotency, RLS & Audit (`RepositoryConnectionServiceImpl`, `JpaRepositoryConnectionStore`, Flyway `V7`):**
   - `RepositoryConnectionServiceImpl` chạy với `Propagation.NOT_SUPPORTED` để **không** giữ kết nối/lock DB qua các lời gọi S01/GitHub; chỉ mở `REQUIRES_NEW` transaction ngắn sau khi mọi bước xác thực đều đạt.
   - Trong `JpaRepositoryConnectionStore`: set `app.tenant_id` qua `set_config(..., true)`, tiêu thụ atomic `github_authorization_contexts` (`AUTHORIZATION_CONSUMED`), chèn/tái sử dụng `repository_connections` (xử lý race đồng thời bắt `SQLState 23505` / `ConstraintViolationException` và reload idempotent `200 REUSED` hoặc `409 REPOSITORY_CONNECTION_CONFLICT`), và ghi bảng audit `repository_connection_audits` trong cùng TX.
   - Bảng `tracked_branches` và field `trackedBranch` không bị đụng tới (giữ nguyên ngoài phạm vi API-047).

---

## Schema Migration `V7` & Lưu ý CI

- [V7__repository_connections_connect_and_audit.sql](../../backend/repository-integration-service/src/main/resources/db/migration/V7__repository_connections_connect_and_audit.sql) thêm cột audit/idempotency cho `repository.repository_connections`, chuẩn hóa `status` (`ACTIVE`/`INACTIVE`) và `github_connection_revision`, thêm unique/index hỗ trợ concurrent connect, cập nhật constraint tiêu thụ `AUTHORIZATION_CONSUMED` cho `repository.github_authorization_contexts`, và tạo bảng `repository.repository_connection_audits` bật `ENABLE` + `FORCE ROW LEVEL SECURITY`.
- **Cấu hình [.github/workflows/backend-ci.yaml](../../.github/workflows/backend-ci.yaml#L38-L39):** đã cập nhật `expected_migrations: 7` và `expected_rls_tables: 12` cho `S02 Repository` sau `V7`; đồng thời cấu hình `spring.test.context.cache.maxSize=4` và `spring.datasource.hikari.maximum-pool-size=6` trong `pom.xml` / `src/test/resources/spring.properties` để không làm tràn 100 kết nối mặc định của `postgres:17` trên CI.

---

## Ma trận mã lỗi (RFC 9457 `application/problem+json`)

- `400`: `INVALID_REQUEST`
- `401`: `UNAUTHENTICATED` (`WWW-Authenticate: Bearer`)
- `403`: `FORBIDDEN_SCOPE`, `GITHUB_INSUFFICIENT_PERMISSIONS`
- `404`: `WORKSPACE_NOT_FOUND`, `AUTHORIZATION_CONTEXT_NOT_FOUND`
- `405`: `METHOD_NOT_ALLOWED` (`Allow: POST`)
- `406`: `NOT_ACCEPTABLE`
- `409`: `AUTHORIZATION_CONTEXT_EXPIRED`, `AUTHORIZATION_CONTEXT_CONSUMED`, `AUTHORIZATION_CONTEXT_NOT_READY`, `AUTHORIZATION_CONFIGURATION_CHANGED`, `GITHUB_REAUTHORIZATION_REQUIRED`, `INSTALLATION_SELECTION_CHANGED`, `REPOSITORY_SELECTION_CHANGED`, `GITHUB_INSTALLATION_SUSPENDED`, `REPOSITORY_IDENTITY_MISMATCH`, `REPOSITORY_CONNECTION_CONFLICT`
- `413`: `PAYLOAD_TOO_LARGE`
- `415`: `UNSUPPORTED_MEDIA_TYPE`
- `500`: `INTERNAL_ERROR`
- `503`: `USER_TOKEN_TRUST_UNAVAILABLE`, `AUTHORIZATION_SERVICE_UNAVAILABLE`, `GITHUB_VERIFICATION_UNAVAILABLE`, `REPOSITORY_PERSISTENCE_UNAVAILABLE`

---

## Kiểm chứng & Trạng thái hiện tại

| Hạng mục | Lệnh / Phạm vi | Kết quả | Trạng thái |
|---|---|---|---|
| **OpenAPI & Gateway static checks** | `python -m openapi_spec_validator contracts/openapi/s02-repository.yaml`, `liv152-repository-connection.json`, `python scripts/validate_gateway_openapi.py` | OpenAPI `OK`; `130` catalogued APIs, `105` Gateway routes, `27` route groups, `0` internal exposure | **PASS** (static) |
| **Unit, HTTP Contract, Persistence RLS & Resilience** | `.\mvnw.cmd -B -ntp clean test '-Dtest=!RepositoryIntegrationServiceApplicationTests'` (PostgreSQL 17 Testcontainers + Flyway V1–V7 + controlled S01/GitHub stubs) | `249` executed PASS (`92/92` test mới LIV-152 + `157/157` S02 hiện hữu), `0` fail, `0` error, `80` skipped (`DB_URL` unset) | **PASS** (controlled — **không** phải E2E thật) |
| **Local `.env` application context test (không có `DB_URL` CI)** | `RepositoryIntegrationServiceApplicationTests` | `.env` trỏ `127.0.0.1:5432` sai password `ld_s02_migrator` khi chạy không có `DB_URL` | **BLOCKED (local `.env`)** |
| **CI-mode Maven `clean verify` (PostgreSQL 17 + `DB_URL` + Flyway/RLS gates)** | `mvnw -B -ntp clean verify` (`SPRING_PROFILES_ACTIVE=db`, `ld_s02_app`/`ld_s02_migrator`) + 2 SQL checks CI | `373` discovered: **`371` executed PASS**, `0` fail, `0` error, `2` skipped (`GitHubLiveIntegrationTests`); Flyway = `7` migrations, RLS = `12` tables | **PASS** (CI-identical) |
| **One-Click Isolated Real-Stack Newman (LIV-152 + Flow 1)** | `python scripts/run_liv152_postman.py --newman` (Gateway + S01 + S02 + Docker PostgreSQL 17 V1–V7 RLS + Redis 8.2 + loopback GitHub HTTP fixture) | `39/39` requests, `39/39` assertions PASS (`0` failed, `0` skipped) qua đủ 7 folder `00`–`06` (`201 CREATED`, `200 REUSED`, `400/401/403/404/405/415`, `409 NOT_READY/CONSUMED/SUSPENDED/REPO_SELECTION_CHANGED/CONFLICT`, `403 GITHUB_INSUFFICIENT_PERMISSIONS`, Grant + `API-038`/`039`, Revocation) | **PASS** (loopback GitHub fixture) |
| **Isolated Real-Stack Newman (Flow 1 + GitHub App thật)** | `python tests/e2e/run_flow1_full_postman.py --collection tests/postman/liv152-repository-connection.postman_collection.json --newman` (PostgreSQL 18 + GitHub App thật) | `51/51` requests, `86/86` assertions PASS (`resolvedSha: 351ee46...`); Folder 3 browser OAuth auto-skip trong `--newman` | **PARTIAL PASS** (cần browser consent tay cho GitHub App thật) |

---

## Hướng dẫn chạy Postman 1-Click (Isolated Real Stack)

1. **Dựng stack thật cô lập (không cần cấu hình tay hay copy-paste từ trình duyệt):**
   ```powershell
   $env:JAVA_HOME = 'C:\Users\admin\.jdks\temurin-21.0.13'
   python scripts/run_liv152_postman.py
   ```
   Script dựng Docker `postgres:17` + `redis:8.2-alpine`, chạy JAR thật của S01, S02, API Gateway và loopback GitHub HTTP fixture, tự động đăng ký 5 user thật, khởi tạo 10 GitHub authorization context (AES-256-GCM) và xuất sẵn `backend/repository-integration-service/target/liv152-postman/PRIVATE.postman_environment.json`, in `READY` và giữ stack chạy cho tới khi tạo file `STOP` hoặc nhấn `Ctrl+C`.
   - Muốn chạy headless qua Newman và tự dọn dẹp: `python scripts/run_liv152_postman.py --newman`.
2. **Chạy trên Postman Desktop:**
   - Import [liv152-repository-connection.postman_collection.json](../../tests/postman/liv152-repository-connection.postman_collection.json) và `backend/repository-integration-service/target/liv152-postman/PRIVATE.postman_environment.json`.
   - Chọn environment vừa import và bấm **Run Collection** 1 lần — toàn bộ 7 folder (`00` -> `06`, `39/39` assertions) chạy tuần tự PASS 100%.

*(Nếu cần test tương tác với GitHub App thật qua browser OAuth consent, dùng `tests/e2e/run_flow1_full_postman.py` + `tests/postman/flow1-full-e2e.postman_collection.json`.)*
