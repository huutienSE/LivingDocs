# LIV-122 — Tài liệu bàn giao và bằng chứng kiểm thử (S02 Authoritative Source SHA)

> **Tóm tắt phạm vi:** Triển khai hai API nội bộ của S02 là `POST /internal/v1/source/resolve` (**API-069**, cho S03) và `POST /internal/v1/source/validate` (**API-070**, cho S04) nhằm tra cứu và xác minh commit head SHA hiện hành từ GitHub theo đúng phạm vi `Tenant / Workspace / repositoryConnectionId`, dùng S01 Service JWT (RS256/JWKS) và HTTPS nội bộ, tuyệt đối không rò rỉ GitHub credentials và fail-closed khi nguồn không xác minh được.
>
> **Giới hạn nghiệm thu & kỷ luật báo cáo:** **Sub-task DONE = code/test/evidence reviewed; parent Story (`LIV-99`) chỉ DONE khi toàn bộ behavior end-to-end (`Gateway → S01 → S04 → S02`) đạt DoD chung.** Bằng chứng dưới đây chứng minh S02 + S01 Service JWT + PostgreSQL (V1–V3) + GitHub App thật hoạt động đúng hợp đồng; **chưa** chứng minh tiến trình S03/S04 gọi S02 end-to-end. Phép đo hiệu năng từng chặng và chốt SLA timeout theo HLD §10.5 được chủ động **gác lại (`DEFERRED / NOT RUN`)** để thực hiện ở đợt riêng.

---

## 1. Thông tin quản trị đầu việc

| Trường | Giá trị |
|---|---|
| **Jira Sub-task** | [LIV-122](https://huutiense25.atlassian.net/browse/LIV-122) |
| **Planning ID** | `S3-US03-T01` |
| **Planned Sprint / Commitment** | `Sprint 3` · `COMMITTED` |
| **Product Outcome / Mục tiêu** | Resolve `repositoryConnectionId` and verify source head currentness without leaking GitHub credentials. |
| **Scope / Công việc** | Repo snapshot/head SHA endpoint internal; signed receipt or verified validation response; compare expected ref. |
| **Acceptance Criteria / Bằng chứng** | Current SHA succeeds; stale/unknown/source unavailable returns explicit fail-closed evidence. |
| **Hard Prerequisite / Phụ thuộc chặn** | `S3-EN01` (S01 Service JWT/JWKS), GitHub test repository connection. |
| **Original Scope / Reference Jira** | [LIV-85](https://huutiense25.atlassian.net/browse/LIV-85), [LIV-90](https://huutiense25.atlassian.net/browse/LIV-90) · Parent Story: [LIV-99](https://huutiense25.atlassian.net/browse/LIV-99) |
| **Suggested Driver** | Nhân |
| **Cross-functional Collaborators** | Tiến |
| **Reviewer / QA Buddy** | Bảo |
| **Nhánh Git & Mốc mã nguồn** | `feature/LIV-122-source-sha-validation` (base `631fc3f` đã merge `origin/develop` gồm LIV-163 PR4 + cập nhật timeout cấu hình được & Postman suite chưa commit) |
| **Ngày lập bàn giao** | `2026-12-02` |

---

## 2. Kiến trúc, Trust Boundary và Luồng thực thi

```mermaid
sequenceDiagram
  participant Caller as S03 (resolve) / S04 (validate)
  participant S01 as S01 Auth (HTTPS)
  participant S02 as S02 Internal Source API (HTTPS)
  participant DB as PostgreSQL S02 (V1-V3, RLS)
  participant GH as GitHub App / GraphQL API

  Caller->>S01: POST /internal/v1/auth/service-tokens (HTTP Basic workload)
  S01-->>Caller: 200 RS256 Service JWT (TTL 60s, aud=livingdocs-s02-internal, exact op/path/scope)
  Caller->>S02: POST /internal/v1/source/resolve hoặc /validate (Bearer Service JWT)
  S02->>S02: Kiểm HTTPS, xác minh RS256/JWKS (0s skew), workload↔op↔path↔repositoryConnectionId
  S02->>DB: TX A (REPEATABLE READ, RLS app.tenant_id): đọc connection, configRevision, tracked branch, observation_version
  Note over S02,GH: Đọc GitHub hoàn toàn ngoài DB transaction
  S02->>GH: Mint installation token phạm vi 1 repo (contents:read, pull_requests:read) + verify /installation/repositories
  S02->>GH: GraphQL ReadTrackedBranch / ReadPullRequestHead (strict repoId, ref, Commit, 40-hex SHA)
  alt GitHub trả lỗi / timeout / mismatch / redirect / >256KiB
    S02-->>Caller: 503 SOURCE_UNAVAILABLE (fail-closed, KHÔNG ghi ABSENT, giữ head cũ)
  else GitHub xác nhận head PRESENT hoặc ABSENT
    S02->>DB: TX B (READ COMMITTED, FOR NO KEY UPDATE + CAS observation_version): ghi V3 source_target_heads
    alt explicitSha / boundHeadSha khác head hiện hành
      S02-->>Caller: 409 STALE_SHA (RFC 9457)
    else Ref vắng mặt đã xác minh trên GitHub
      S02-->>Caller: 404 UNKNOWN_REF (RFC 9457)
    else Hiện hành (CURRENT)
      S02-->>Caller: 200 SOURCE_RESOLVED (API-069) hoặc 200 SOURCE_VALIDATED (API-070, PASS/CURRENT, TTL 30s)
    end
  end
```

### Nguyên tắc bảo mật & ranh giới sở hữu đã áp dụng
1. **Internal-only & chặn ở Gateway:** Cả hai endpoint `/internal/v1/source/resolve` và `/internal/v1/source/validate` đều bị `GatewaySecurityConfig` chặn công khai (`denyAll()`). S02 từ chối HTTP không mã hóa bằng `503 SOURCE_UNAVAILABLE` (`SourceTransportFilter`), không redirect.
2. **Xác thực Service JWT từ S01 (không gọi S01 đồng bộ mỗi request):** S02 dùng JWKS RS256 của S01 (`livingdocs.source.security.service-jwks-uri`, fail-closed nếu trống). Ràng buộc chặt: `iss=urn:livingdocs:s01`, `aud=["livingdocs-s02-internal"]`, `token_use="service"`, `exp - iat <= 60s`, không nhận clock skew (`Duration.ZERO`), ép đúng cặp `("workload:s03", "source:resolve", "/internal/v1/source/resolve")` và `("workload:s04", "source:validate", "/internal/v1/source/validate")`, đồng thời cấm claim `action` và `actor_token_sha256` của API-039.
3. **Không rò rỉ GitHub credentials:** Khóa `.pem` GitHub App nằm ngoài repo (`LIVINGDOCS_SOURCE_GITHUB_KEYDIRECTORY`, bảo vệ path traversal), installation token được xin phạm vi tối thiểu cho đúng 1 `repository_id` với quyền `contents:read` + `pull_requests:read` và không bao giờ xuất hiện trong HTTP response hay log lỗi.
4. **Fail-closed tuyệt đối:** Mọi lỗi upstream (HTTP `401/403/404/429/5xx`, redirect, GraphQL `errors`, response > 256 KiB, sai `fullDatabaseId`, SHA không hợp lệ, timeout) đều trả `503 SOURCE_UNAVAILABLE` và giữ nguyên trạng thái `source_target_heads` tốt gần nhất.

---

## 3. Hợp đồng HTTP & Ma trận phản hồi

Contract tĩnh nằm tại [contracts/openapi/s02-repository.yaml](../../../contracts/openapi/s02-repository.yaml) (hiện giữ trạng thái `INTERNAL_CANDIDATE`, `gatewayEnabled: false`). Mọi phản hồi từ `/internal/v1/source/**` đều kèm `Cache-Control: no-store` và echo `X-Correlation-ID`.

| Endpoint | OperationId | Workload | Success (`200`, `SuccessResponse<T>`) | Các mã lỗi chính (`application/problem+json`, RFC 9457) |
|---|---|---|---|---|
| `POST /internal/v1/source/resolve` | `api069_post` | `workload:s03` (`source:resolve`) | `code: SOURCE_RESOLVED` · trả `tenantId`, `workspaceId`, `repositoryConnectionId`, `targetKind`, `targetRef`, `resolvedSha`, `configRevision`, `observedAt` | `400 INVALID_REQUEST`, `401 INVALID_SERVICE_IDENTITY`, `403 FORBIDDEN_SCOPE`, `404 UNKNOWN_CONNECTION` / `UNKNOWN_REF`, `405 METHOD_NOT_ALLOWED`, `409 CONNECTION_INACTIVE` / `STALE_SHA` / `SOURCE_OBSERVATION_CONFLICT`, `413 PAYLOAD_TOO_LARGE`, `415 UNSUPPORTED_MEDIA_TYPE`, `503 SOURCE_UNAVAILABLE` |
| `POST /internal/v1/source/validate` | `api070_post` | `workload:s04` (`source:validate`) | `code: SOURCE_VALIDATED` · trả `validationId`, `validationStatus=PASS`, `reason=CURRENT`, `validatedHeadSha`, `configRevision`, `sourceRevision`, `checkedAt`, `expiresAt` (TTL 30s) | Như trên, bổ sung `409 CONFIG_CHANGED` (lệch `configRevision`) và `409 VALIDATION_EXPIRED` (quá TTL bằng chứng) |

---

## 4. Database, Migrations & Trust Boundary (Schema `repository`)

Flyway sở hữu toàn bộ DDL (`spring.jpa.hibernate.ddl-auto=validate`, `open-in-view=false`), runtime role `ld_s02_app` không có `BYPASSRLS` và mọi truy vấn đều đặt transaction-local `set_config('app.tenant_id', ..., true)`.

| Migration | Nội dung chính |
|---|---|
| [V1](../../../backend/repository-integration-service/src/main/resources/db/migration/V1__create_repository_integration_tables.sql) | 9 bảng nền (`github_connections`, `repository_connections`, `tracked_branches`, `trigger_policy_revisions`, `webhook_deliveries`, `source_revisions`, `source_validation_receipts`, `export_operations`, `export_provenance`) kèm RLS theo `tenant_id`. |
| [V2](../../../backend/repository-integration-service/src/main/resources/db/migration/V2__add_source_configuration_revisions.sql) | Sequence `source_configuration_revision_seq` và triggers tự tăng `config_revision` khi cấu hình GitHub, connection hoặc tracked branches thay đổi. |
| [V3](../../../backend/repository-integration-service/src/main/resources/db/migration/V3__add_source_target_heads.sql) | Bảng `repository.source_target_heads` (`PRESENT`/`ABSENT`, `FORCE ROW LEVEL SECURITY`, quyền `UPDATE` giới hạn theo cột, không có `DELETE`). Tách biệt `observation_version` (tăng mỗi lượt CAS) và `source_revision` (chỉ tăng khi `(head_state, source_repository_id, head_sha)` thực sự đổi — hỗ trợ ABA `A → B → A`). |

---

## 5. Bản đồ mã nguồn bàn giao (S02)

Prefix chung: `backend/repository-integration-service/src/main/java/com/livingdocs/`

| Nhóm | Tệp chính | Trách nhiệm |
|---|---|---|
| **HTTP Adapter** | `controller/SourceController.java`, `mapper/SourceHttpMapper.java`, `dto/request/*`, `dto/response/*` | Nhận request `@Valid`, kiểm quyền connection từ `SourceServiceAuthentication`, ánh xạ MapStruct, trả `SuccessResponse<T>`. |
| **Service nghiệp vụ** | `service/SourceResolveService.java`, `service/SourceValidationService.java`, `service/GitHubSourceLookup.java` và 3 lớp trong `service/impl/*` + `SourceRequestExecutor.java` | Orchestration 2-TX ngoài GitHub call, virtual-thread bounded concurrency (`Semaphore`), monotonic `SourceRequestDeadline` (`livingdocs.source.request-timeout`, mặc định `15s`). |
| **GitHub Client** | `client/GitHubHttp.java`, `client/GitHubInstallationTokenProvider.java`, `client/GitHubSourceClient.java` | RS256 GitHub App JWT, narrowed installation token + LRU cache + `/installation/repositories` recheck, GraphQL strict verification, giới hạn 256 KiB, `Redirect.NEVER`. |
| **Security & Error** | `config/SourceSecurityConfiguration.java`, `config/SourceServiceJwtConfiguration.java`, `security/S01SourceServiceIdentityMapper.java`, `security/SourceTransportFilter.java`, `security/SourceBodyLimitFilter.java`, `security/SourceCorrelationFilter.java`, `exception/SourceApiError.java`, `exception/SourceProblems.java`, `exception/GlobalExceptionHandler.java` | TLS enforcement, S01 JWKS RS256 decoder, 16 KiB body cap, RFC 9457 Problem JSON không lộ secret. |
| **Persistence** | `repository/JpaConnectionLookup.java`, `repository/JpaSourceObservationStore.java`, `repository/SourceRequestDatabase.java`, `entity/SourceTargetHeadEntity.java` | TX A (`REPEATABLE READ`), TX B (`READ COMMITTED` + `FOR NO KEY UPDATE` + CAS), áp `statement_timeout` & `lock_timeout` theo deadline còn lại. |
| **Cấu hình timeout (mới cập nhật 01/12)** | `config/GitHubAppProperties.java`, `client/GitHubHttp.java` | Tách `connectTimeout` và `readTimeout` cấu hình được qua `livingdocs.source.github.connect-timeout` / `read-timeout` (mặc định `5s`, vẫn kẹp trong `SourceRequestDeadline` `15s`) thay cho giá trị hardcode `2s` trước đây gây `503` khi độ trễ mạng tới `api.github.com` vượt `2.0s`. |
| **Test & Runner** | 13 test classes tại `backend/repository-integration-service/src/test/...`, [scripts/verify_liv122.py](../../../scripts/verify_liv122.py), [tests/postman/liv122-source-sha.postman_collection.json](../../../tests/postman/liv122-source-sha.postman_collection.json) | Unit, controlled HTTP error matrix, OpenAPI conformance, PostgreSQL RLS/CAS/ABA, Live GitHub integration, HTTPS Python verifier và bộ Postman/Newman 21 requests. |

---

## 6. Bằng chứng kiểm thử thực tế

### 6.1. Kết quả kiểm chứng trên `HEAD 631fc3f` + timeout fix (ngày 2026-12-01)

| Bộ kiểm thử | Môi trường | Kết quả | Chi tiết |
|---|---|---|---|
| **S02 Maven Full Suite (`-Dlivingdocs.github.live=true`)** | Windows, Temurin JDK 21.0.13, PostgreSQL 17 Docker (`livingdocs-postgres-1`, V1–V3), GitHub App thật (`TienTuiTeen1405/livingdocs-s02-test`) | **PASS (`155/155`)** | `Failures: 0, Errors: 0, Skipped: 0`. Gồm: `GitHubInstallationTokenProviderTests` (12), `GitHubSourceClientTests` (31 — phủ lỗi 401/403/404/429/500/302/GraphQL errors/timeout/oversize/fork PR), `SourceHttpDefaultsTests` (3), `SourceHttpTests` (11 — gồm đối chiếu runtime `/v3/api-docs` với `s02-repository.yaml`), `SourceServiceJwtHttpTests` (14), `RepositoryEntityPersistenceTests` (14), `JpaConnectionLookupTests` (15), `RepositoryIntegrationServiceApplicationTests` (1), `SourceObservationPersistenceTests` (15 — RLS/CAS/ABA/concurrent first-write), `GitHubLiveIntegrationTests` (2 — `LIV-122 LIVE PASS` & workspace isolation), `SourceRequestExecutorTests` (3), `SourceResolveServiceTests` (1), `SourceValidationServiceTests` (33). |
| **Postman / Newman Full Suite (`liv122-source-sha.postman_collection.json`)** | S01 HTTPS (`https://127.0.0.1:18481`), S02 HTTPS (`https://127.0.0.1:18482`), Gateway (`http://127.0.0.1:8080`), local CA truststore, PostgreSQL 17, GitHub App thật | **PASS (`21/21`)** | `21 requests, 21 assertions, 0 failed`. Phủ trọn: Folder 01 API-069 (`200 SOURCE_RESOLVED`, `409 STALE_SHA`), Folder 02 API-070 (`200 PASS/CURRENT`, `409 STALE_SHA`, `409 CONFIG_CHANGED`), Folder 03 PR #1 (`200` đúng head SHA `4a15cb6bf9d9b523e169addb13f1a77b4fe8b51c` ≠ merge SHA), Folder 04 bảo mật/phạm vi/contract (12/12: `403` cross-op & connection mismatch, `404` wrong workspace & untracked branch, `401` missing/malformed JWT, `400` unknown JSON field, `405` GET + `Allow: POST`, `415` `text/plain`, Gateway chặn `/internal/v1/source/resolve` `401`). |
| **Đối chiếu DB V3 (`repository.source_target_heads`)** | PostgreSQL 17 (`livingdocs-postgres-1`) | **PASS** | `refs/heads/main` (`12200000-...-0014`): `head_state=PRESENT`, `head_sha=351ee46328288729148635e218491be161767f77`, `source_revision=1` (giữ nguyên `PRESENT` ngay cả khi từng gặp `503` timeout ở bản `2s`). `PR #1`: `PRESENT`, `head_sha=4a15cb6bf9d9b523e169addb13f1a77b4fe8b51c`, `source_revision=1`. |

### 6.2. Bằng chứng bổ sung đã ghi nhận trước đó (27/11/2026)
Chi tiết nằm tại [LIV-122-Ke-hoach-tich-hop-Service-JWT.md](LIV-122-Ke-hoach-tich-hop-Service-JWT.md):
* **Chuyển đầu nguồn thật (`A → B → C`) trên nhánh `test2`:** `sourceRevision` tăng `1 → 2` khi commit đổi từ `4eaae72...` sang `b26ba42...`; gửi SHA cũ bị từ chối `409 STALE_SHA`; gọi lặp SHA hiện hành giữ nguyên `sourceRevision=2`.
* **Nhánh chứa dấu `/` (`codex/liv122-head-slash`) xóa thật rồi phục hồi trên GitHub:** chuyển trạng thái `PRESENT (rev 1) → ABSENT (404 UNKNOWN_REF, rev 2) → PRESENT (rev 3)`.

---

## 7. Hướng dẫn tái lập kiểm thử cho Reviewer / QA (Bảo & Tiến)

### Bước 1 — Chuẩn bị PostgreSQL & quyền DBA (nếu nâng từ S01 V6)
```powershell
docker start livingdocs-postgres-1 livingdocs-redis-1
# Chỉ cần chạy 1 lần nếu DB chưa có role ld_s01_http_writer cho S01 V7+:
Get-Content -LiteralPath infrastructure/docker/http-writer-role.sql -Raw |
  docker exec -i livingdocs-postgres-1 psql -U postgres -d livingdocs -X -v ON_ERROR_STOP=1
```

### Bước 2 — Chạy trọn bộ 155/155 bài Maven test của S02 (PowerShell, JDK 21)
```powershell
$env:JAVA_HOME = "C:\Users\admin\.jdks\temurin-21.0.13"   # đổi theo đường dẫn JDK 21 của máy
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
Get-Content backend/repository-integration-service/.env | Where-Object { $_ -and -not $_.TrimStart().StartsWith('#') } | ForEach-Object {
  $p = $_ -split '=', 2
  if ($p.Length -eq 2) { [Environment]::SetEnvironmentVariable($p[0].Trim(), $p[1].Trim(), 'Process') }
}
$env:SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE = "4"
Set-Location backend/repository-integration-service
.\mvnw.cmd -B -ntp '-Dlivingdocs.github.live=true' test
```
*Kỳ vọng:* `Tests run: 155, Failures: 0, Errors: 0, Skipped: 0`. (Nếu bỏ `-Dlivingdocs.github.live=true`, `GitHubLiveIntegrationTests` sẽ báo `Skipped: 2` — chỉ dùng cho offline regression).

### Bước 3 — Chạy Postman / Newman qua HTTPS S01 ↔ S02
1. Khởi động S01 (`https://127.0.0.1:18481`, có `S01_WORKLOAD_REGISTRY_PATH` đăng ký `s03`/`s04`) và S02 (`https://127.0.0.1:18482`, có `LIVINGDOCS_SOURCE_SERVICE_JWKS_URI=https://127.0.0.1:18481/.well-known/jwks.json` và truststore chứa local CA + JDK `cacerts`).
2. Import vào Postman Desktop hoặc chạy bằng Newman:
   * Collection: [tests/postman/liv122-source-sha.postman_collection.json](../../../tests/postman/liv122-source-sha.postman_collection.json)
   * Private environment ngoài Git (cung cấp `s03WorkloadBasic`, `s04WorkloadBasic`, `tenantId`, `workspaceId`, `otherWorkspaceId`, `repositoryConnectionId`, `expectedSha`, `prRef`, `expectedPrSha`).
```powershell
npx --yes newman run tests/postman/liv122-source-sha.postman_collection.json `
  -e "<PATH_TO_PRIVATE_ENV_JSON>" `
  --ssl-extra-ca-certs "<PATH_TO_LOCAL_CA_PEM>" `
  --reporters cli
```

### Bước 4 — Kiểm tra bảng V3 trong PostgreSQL
```powershell
docker exec livingdocs-postgres-1 psql -U postgres -d livingdocs -X -c `
  "SELECT repository_connection_id, target_kind, target_ref, head_state, head_sha, observation_version, source_revision, observed_at FROM repository.source_target_heads ORDER BY observed_at DESC LIMIT 10;"
```

---

## 8. Bàn giao tích hợp cho S03 / S04 và các hạng mục còn mở

### Hợp đồng tiêu thụ cho consumer (`S03` & `S04`)
* **S03 (`source:resolve` → `API-069`):** Xin Service JWT 60s từ S01 (`aud=livingdocs-s02-internal`, `operation=source:resolve`, `path=/internal/v1/source/resolve`, kèm `tenantId/workspaceId/repositoryConnectionId`) rồi gọi `POST /internal/v1/source/resolve` qua HTTPS nội bộ.
* **S04 (`source:validate` → `API-070`, phục vụ `LIV-123` / `LIV-99`):** Xin Service JWT 60s (`operation=source:validate`, `path=/internal/v1/source/validate`), gửi `boundHeadSha` + `configRevision` của `DocumentVersion`. Chỉ được phép chuyển trạng thái `PUBLISHED` khi nhận `200 SOURCE_VALIDATED`, `validationStatus=PASS`, `reason=CURRENT` và kiểm `now + clockSkewMargin < expiresAt`. Mọi `404/409/503` phải chặn publish (fail-closed).

### Hạng mục chủ động gác lại / Giới hạn chưa bao phủ (trung thực theo DoD)

| Hạng mục | Trạng thái | Ghi chú |
|---|---|---|
| **Đo hiệu năng từng chặng & chốt SLA timeout (HLD §10.5)** | `DEFERRED / NOT RUN` | Chủ động gác lại theo quyết định ngày 02/12/2026; chi tiết kế hoạch tại [LIV-122-Do-hieu-nang-va-chot-timeout.md](LIV-122-Do-hieu-nang-va-chot-timeout.md). Giá trị `15s` request budget và `5s` GitHub connect/read timeout hiện là cấu hình local/dev, chưa phải SLA production. |
| **PR từ fork & Revoke quyền GitHub App trên GitHub thật** | `CONTROLLED PASS / LIVE NOT RUN` | Đã chứng minh đầy đủ ở tầng unit/persistence (`GitHubSourceClientTests`, `SourceObservationPersistenceTests`, `SourceValidationServiceTests`); chưa chạy trên fixture fork/revoked App thật. |
| **Tích hợp tiến trình S03 / S04 End-to-End (Golden Flow 1)** | `BLOCKED / OUT OF SCOPE` | S03 và S04 chưa triển khai controller/service nghiệp vụ trên checkout hiện tại; thuộc phạm vi `LIV-123` và parent Story `LIV-99`. |
| **Public GitHub Connect (`API-046–059`), S02 Binding Verify (`LIV-155`), Webhook (`API-068`)** | `OUT OF SCOPE` | Thuộc các task riêng (`LIV-151`, `LIV-155`, `LIV-85`). Không dùng `API-070` thay cho `LIV-155`. |

---

## 9. Tài liệu tham chiếu liên quan
* [HLD và kế hoạch triển khai LIV-122](S02-LIV-122-HLD-va-ke-hoach-trien-khai.md)
* [Hợp đồng Service JWT S01–S02](S02-S01-Service-Identity-Integration-Contract.md)
* [Kế hoạch và bằng chứng tích hợp Service JWT](LIV-122-Ke-hoach-tich-hop-Service-JWT.md)
* [Runbook kiểm thử GitHub thật](LIV-122-Kiem-thu-GitHub-that.md)
* [Kế hoạch đo hiệu năng và chốt timeout (gác lại)](LIV-122-Do-hieu-nang-va-chot-timeout.md)
* [Master Decisions & Technical Rules](../../engineering/LivingDocs_Master_Decisions_Technical_Rules_Team_Agent_Handoff_2026-11-13.md) · [Backend Engineering Standards v3](../../engineering/LivingDocs_Backend_Engineering_Standards_v3.md)
