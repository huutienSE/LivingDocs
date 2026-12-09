# LIV-153 — S02 API-048: Implementation Summary & Handoff

## 1. Overview & Approved Decisions (`D01`–`D06`, `Q1-B1`, `Q2`–`Q6`)

- **Endpoint:** `GET /api/v1/workspaces/{workspaceId}/repository-connections` (`operationId: api048_get`, `x-api-id: API-048`, `x-contract-state: IN_PROGRESS`).
- **Branch:** `feature/LIV-153-s02-list-repository-connections` (from `275b2e9` / `origin/develop`).
- **Zero S01 Edits (`Q1-B1`):** `backend/identity-organization-service` and `contracts/openapi/s01-identity.yaml` are completely untouched. S02 reuses S01 `API-038` (`GET /api/v1/users/me/access-context`) with configurable permission gates:
  - Read gate (`WORKSPACE_VIEW`): missing Workspace, `tenantId == null`, missing grant, or missing `WORKSPACE_VIEW` all return indistinguishable `404 WORKSPACE_NOT_FOUND` (`D05`, `Q4`).
  - Admin tier: `tenantPermissions.contains(TENANT_ADMIN)` (or configured `adminWorkspacePermission`), **never** using role-name heuristics and **never** reusing `REPOSITORY_CONNECT`.
  - Fail-closed `503 AUTHORIZATION_SERVICE_UNAVAILABLE` on S01 error, timeout (`1500ms`), stale snapshot (`> 5s`), malformed payload, or identity mismatch.
- **Metadata Projection (`D02`):**
  - Repository Consumer receives `RepositoryConnectionListItemView` (4 common fields: `repositoryConnectionId`, `repositoryFullName`, `defaultBranch`, `status`) — admin-only fields are physically absent from the DTO/JSON (never serialized as `null`).
  - Connection Administrator (including dual-permission actors) receives `AdminRepositoryConnectionListItemView` (+4 operational fields: `githubConnectionId`, `externalRepoId`, `createdAt`, `updatedAt`).
  - `workspaceId`, `credentialRef`, and tokens are never exposed. `repositoryFullName` and `defaultBranch` are `nullable: true` (`Q3`).
- **Status & Deletion (`D03`, `Q2`):**
  - Canonical status set: `{ACTIVE, INACTIVE, REAUTHORIZATION_REQUIRED, DISCONNECTED, DELETED}`.
  - Admin sees all `status <> 'DELETED'` rows in the authorized Tenant/Workspace; Consumer sees only `ACTIVE` rows within S01 `grant.repositoryIds` (unknown/unmapped statuses excluded).
  - Defense-in-depth fail-closed guard: `JpaRepositoryConnectionListStore` and `RepositoryConnectionMapper` validate every persisted `status` against `RepositoryConnectionStatus.ADMIN_VISIBLE_STATUSES` / `CONSUMER_USABLE_STATUSES` and fail closed with `503 REPOSITORY_PERSISTENCE_UNAVAILABLE` if an unknown/non-canonical status is encountered in Admin reads.
- **Pagination & Deterministic Sort (`D04`, `Q3`, `Q5`):**
  - Zero-based pagination (`page >= 0`, `size >= 1`, `default-page-size = 20`, `max-page-size = 100`). `size > maxPageSize` returns `400 INVALID_REQUEST` (no silent clamp).
  - Client `sort`, unknown, empty, or duplicate query params return `400 INVALID_REQUEST`.
  - Fixed PostgreSQL sort: `ORDER BY repository_full_name ASC NULLS LAST, repository_connection_id ASC`. Out-of-range page returns `200` with `items: []` and exact `totalElements`.
- **Exact `COUNT(*)`, Isolation & Query Budget (`D06`, `Q5`):**
  - `JpaRepositoryConnectionListStore` executes `COUNT(*)` and `PAGE` inside a single `PROPAGATION_REQUIRES_NEW`, `ISOLATION_REPEATABLE_READ`, `readOnly = true` transaction with `set_config('app.tenant_id', :tenant, true)` (RLS) and remaining-budget `set_config('statement_timeout', :ms, true)` before each SQL statement.
  - Strictly read-only (no DB writes, no audit rows, no GitHub API calls). Timeout or DB error fails closed with `503 REPOSITORY_PERSISTENCE_UNAVAILABLE`.
  - `GitHubAuthorizationSecurityConfiguration` and `RepositoryConnectionController` isolate `GET` (`5s`, `REPOSITORY_PERSISTENCE_UNAVAILABLE`) from `API-047 POST` (`10s`, `GITHUB_VERIFICATION_UNAVAILABLE`), with `Allow: GET, POST` on `405`.

## 2. Database Migrations & `EXPLAIN (ANALYZE, BUFFERS)` Decision

- **No Flyway `V8` migration added (`V1`–`V7` unchanged):**
  - `Q2` uses existing `status = 'DELETED'` semantics (5 child tables have `ON DELETE RESTRICT` FKs).
  - Measured `EXPLAIN (ANALYZE, BUFFERS)` on PostgreSQL 17 Testcontainers (`RepositoryConnectionListPersistenceTests.explainAnalyzeBuffersCaptureForAdminAndConsumerQueries`) confirmed optimal sub-millisecond Index Scans with zero Sequential Scans:
    - **Admin Page (30 rows):** `Index Scan using idx_repository_connections_tenant_workspace` (`actual time=0.023..0.040`), `Sort Key: repository_full_name, repository_connection_id` (`quicksort Memory: 32kB`), `Buffers: shared hit=3`, total `0.102 ms`.
    - **Consumer Page (10 scoped IDs):** `Index Scan using uq_repository_connections_tenant_id` (`actual time=0.013..0.017`), `Buffers: shared hit=2`, total `0.047 ms`.
  - `.github/workflows/backend-ci.yaml` gates (`expected_migrations: 7`, `expected_rls_tables: 12`) remain untouched.

## 3. End-to-End Flow Trace (`New / Modified / Reused`)

| Layer / Slice | Symbol | File | Change Type | Role |
|---|---|---|---|---|
| Gateway | `s02-get-api-046-057` | `infrastructure/api-gateway/src/main/resources/application.yaml` | `Reused (Unchanged)` | Routes `GET /api/v1/workspaces/{workspaceId}/repository-connections` to S02 |
| Slice 3 | `GitHubAuthorizationSecurityConfiguration`, `GitHubAuthorizationDeadlineFilter` | `config/GitHubAuthorizationSecurityConfiguration.java`, `security/GitHubAuthorizationDeadlineFilter.java` | `Modified` | Method-aware `GET` (`5s` / `REPOSITORY_PERSISTENCE_UNAVAILABLE`) vs `POST` (`10s` / `GITHUB_VERIFICATION_UNAVAILABLE`) deadline |
| Slice 3 | `RepositoryConnectionRequestFilter` | `security/RepositoryConnectionRequestFilter.java` | `Modified` | Enforces UUID, `Accept`, strict `GET` query params (`page`/`size` only); preserves `POST` unchanged |
| Slice 3 | `RepositoryConnectionProblems` | `exception/RepositoryConnectionProblems.java` | `Modified` | Emits `Allow: GET, POST` on `405 METHOD_NOT_ALLOWED` |
| Slice 3 | `RepositoryConnectionController.list` | `controller/RepositoryConnectionController.java` | `New` (in Modified file) | Validates `page`/`size`, executes under request deadline, maps `GitHubAuthorizationException` to `503 REPOSITORY_PERSISTENCE_UNAVAILABLE` |
| Slice 3 | `GitHubAuthorizationRequestExecutor.execute`, `SourceCorrelationFilter`, `SuccessResponse` | `service/impl/GitHubAuthorizationRequestExecutor.java`, `security/SourceCorrelationFilter.java`, `dto/response/SuccessResponse.java` | `Reused (Unchanged)` | Correlation ID, virtual-thread deadline execution, typed response envelope |
| Slice 2 | `RepositoryConnectionQueryServiceImpl.list` | `service/impl/RepositoryConnectionQueryServiceImpl.java` | `New` | `NOT_SUPPORTED` orchestration, empty Consumer scope short-circuit, bounded Micrometer metrics |
| Slice 1 | `S01RepositoryConnectionReadAuthorityClient.authorizeRead` | `client/S01RepositoryConnectionReadAuthorityClient.java` | `New` | `Q1-B1` permission-only gate & indistinguishable `404 WORKSPACE_NOT_FOUND` |
| Slice 1 | `S01AccessContextClient.read`, `S01AccessSnapshot` | `client/S01AccessContextClient.java`, `model/S01AccessSnapshot.java` | `Modified` | Fresh `API-038` call (`s01SnapshotMaxAge = 5s`), preserves `tenantPermissions` & `repositoryIds` |
| Slice 2 | `JpaRepositoryConnectionListStore.findPage`, `RepositoryConnectionRepository` | `repository/JpaRepositoryConnectionListStore.java`, `repository/RepositoryConnectionRepository.java` | `New` / `Modified` | `REPEATABLE READ` exact `COUNT(*)` + fixed-sort `PAGE` under `app.tenant_id` RLS & `statement_timeout` |
| Slice 3 | `RepositoryConnectionMapper` | `mapper/RepositoryConnectionMapper.java` | `Modified` | Maps `CONSUMER` (4 fields) vs `ADMIN` (8 fields) |

## 4. Verification Evidence & Audit Summary

- **Static OpenAPI & Gateway Validators (`PASS`):**
  - `python -m openapi_spec_validator contracts/openapi/s02-repository.yaml` → `OK` (`exit 0`).
  - `python scripts/validate_gateway_openapi.py` → `PASS` (`132 catalogued APIs; 109 exact Gateway method+path entries; 28 route groups; no internal exposure`).
- **Full S02 Maven Suite (`.\mvnw.cmd -B -ntp clean test` with Docker PostgreSQL 17 Testcontainers):**
  - **LIV-153 (`57/57 PASS`):** `S01RepositoryConnectionReadAuthorityTests` (`10/10`), `RepositoryConnectionListHttpContractTests` (`30/30`), `RepositoryConnectionListPersistenceTests` (`9/9`), `RepositoryConnectionListResilienceTests` (`4/4`), `RepositoryConnectionQueryServiceTests` (`4/4`).
  - **API-047 Regression (`86/86 PASS`):** `S01RepositoryConnectAuthorityTests` (`8/8`), `RepositoryConnectionHttpContractTests` (`63/63`), `RepositoryConnectionPersistenceTests` (`7/7`), `RepositoryConnectionResilienceTests` (`5/5`), `RepositoryConnectionServiceTests` (`3/3`).
  - **Module Summary (`Tests run: 385, Failures: 0, Errors: 1, Skipped: 80`):** `304/305` executed tests passed (`80` skipped because `DB_URL` is unset for live-GitHub tests); the single error is pre-existing bare `RepositoryIntegrationServiceApplicationTests.contextLoads` failing against local Windows PostgreSQL credentials (`FATAL: password authentication failed for user "ld_s02_migrator"`).
- **Unbiased 2-Axis Audit:** Completed by independent subagent; 3 remediation commits (`deecf23`, `460e0df`, `6456047`) resolved test lock mode (`ACCESS EXCLUSIVE`), JWKS warm-up, Postman runner stack alignment, `POST` filter precedence, and S01 error-path timing metric.
- **Live Newman (`python scripts/run_liv153_postman.py --newman`):** **`PASS`** (`exitCode: 0`, `42/42` requests, `65/65` assertions, `0` failed, `0` skipped) against isolated real `S01 + S02 + API Gateway + PostgreSQL 17 (RLS) + Redis 8.2` stack. See [LIV-153-API-048-Postman-Guide.md](S02/LIV-153-API-048-Postman-Guide.md).

## 5. Known Limitations & Future Task Impact

- Under `Q1-B1` (zero S01 edits), `S01 API-038` swallows internal `RepositoryBindingClient.Unavailable` into `HTTP 200` with `effectiveReason = "BINDING_UNVERIFIED"` (data remains fail-safe; no unauthorized repo leaks, though S02 cannot emit `503` for that internal S01 callback).
- `TECHNICAL_LEAD` without `TENANT_ADMIN` receives Consumer view until S01 adds `REPOSITORY_CONNECTION_ADMIN`.
- Future tasks `LIV-154` (API-049), `LIV-158` (API-050), and `LIV-159` (API-051) should respect the canonical status set `{ACTIVE, INACTIVE, REAUTHORIZATION_REQUIRED, DISCONNECTED, DELETED}` and preserve `API-047`/`API-048` contracts.
