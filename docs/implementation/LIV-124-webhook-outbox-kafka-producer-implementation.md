# LIV-124 — S02 API-068: GitHub Webhook Durable Admission, Transactional Outbox & Kafka Producer (PR4)

## 1. Tổng quan & Quyết định đã chốt (`Q1–Q5`)

- **Nhánh:** `feature/LIV-124-webhook-outbox-kafka-producer` (tách từ `origin/develop` ở `cdb27b0`, đã merge `origin/develop` `8f54566` tại `de4842d` với 0 xung đột).
- **Endpoint:** `POST /integrations/github/webhooks` (`operationId: api068_post`, `x-api-id: API-068`, `x-contract-state: IMPLEMENTED`, `x-gateway-exposure: enabled-opt-in`).
- **Fail-closed mặc định:** `LIVINGDOCS_WEBHOOK_ADMISSION_ENABLED=false`, `LIVINGDOCS_OUTBOX_ENABLED=false`, `GATEWAY_GITHUB_WEBHOOK_ENABLED=false` trên `application.yaml`, `compose.yaml` và `.env.example`.
- **Q1 (Gateway & S02):** Bật `API-068` có kiểm soát trên S02 (trả `503 WEBHOOK_INGRESS_DISABLED` khi tắt, `503 WEBHOOK_SECRET_UNAVAILABLE` khi thiếu/lỗi secret) và mở route opt-in trên API Gateway (`GitHubWebhookSecurityConfig` ở `@Order(-2)`). `TrustedIdentityHeaderFilter` gỡ mọi header identity/tenant giả mạo trước khi forward raw body sang S02.
- **Q2 (Outbox Retry & Kafka Topic):** Topic `livingdocs.repository.events.v1` mặc định **`3` partitions**, `replicationFactor=1`, được `KafkaAdmin` + `NewTopic` khởi tạo tự động khi `livingdocs.outbox.enabled=true` và `livingdocs.outbox.auto-create-topic=true`. Backoff luỹ thừa có chặn trên (`1s -> 60s`), `maxAttempts` cấu hình được (mặc định `20`), hết lượt chuyển sang `DEAD` kèm `dead_lettered_at`.
- **Q3 (HTTP Semantics):** Trùng `X-GitHub-Delivery` -> `202` (`DUPLICATE`); sự kiện bị bỏ qua / lifecycle-only / nhánh chưa track -> `202` (`IGNORED`); lỗi một phần khi fan-out đa tenant -> `503` để GitHub retry an toàn (tenant đã commit trước đó được dedupe tự động khi retry).
- **Q4 (API-068 Response Contract):** `202 Accepted` với `{ deliveryId, outcome, acceptedCount }`, `Cache-Control: no-store`, đồng bộ `X-Correlation-ID`; các lỗi trả RFC 9457 `application/problem+json` + `Cache-Control: no-store` (`400`, `401` không `WWW-Authenticate: Bearer`, `405` `Allow: POST`, `413`, `415`, `500`, `503`).
- **Q5 (Frozen C1 Schema):** Không chỉnh sửa `contracts/events/repository-source-event.v1.schema.json`. `C1RepositoryEventFactory` tự kiểm tra toàn bộ ràng buộc C1 v1 trước khi lưu outbox.

---

## 2. Migration `V11` & PostgreSQL RLS

- **`V11__webhook_admission_and_outbox.sql`:**
  - `repository.webhook_deliveries`: bật `FORCE ROW LEVEL SECURITY` trên bảng có sẵn từ V10.
  - `repository.webhook_occurrences`: sổ cái occurrence append-only theo tenant (`OUTBOX_ENQUEUED` / `LIFECYCLE_INVALIDATED`), ràng buộc `target_kind IN ('TRACKED_BRANCH', 'PULL_REQUEST')`, unique `(tenant_id, repository_connection_id, logical_occurrence_key)`, `FORCE RLS`, `ld_s02_app` chỉ có `SELECT, INSERT`.
  - `repository.repository_event_outbox`: lưu payload JSONB C1 v1 bất biến, `partition_key` (`v1:<sha256>`), trạng thái (`PENDING`, `IN_PROGRESS`, `PUBLISHED`, `DEAD`), lease metadata và chỉ mục từng phần cho `PENDING` / `IN_PROGRESS`.
  - Trigger `trg_repo_event_outbox_immutable` (`SET search_path = pg_catalog`): chặn mọi thay đổi `event_id`, `payload`, `topic`, `partition_key`, `correlation_id` và các trường bất biến khi retry.
  - Ba hàm `SECURITY DEFINER SET search_path = pg_catalog` (`OWNER TO ld_s02_migrator`, `REVOKE ALL FROM PUBLIC`, `GRANT EXECUTE TO ld_s02_app`):
    - `claim_repository_event_outbox`: tự động chuyển các lease hết hạn đã đạt `attempt_count >= max_attempts` sang `DEAD` (`LEASE_EXHAUSTED`), lọc `attempt_count < max_attempts`, dùng `FOR UPDATE SKIP LOCKED` và cấp `lease_token` mới.
    - `complete_repository_event_outbox`: xác thực `status = 'IN_PROGRESS'` và `lease_token` khớp trước khi chuyển `PUBLISHED`.
    - `fail_repository_event_outbox`: xác thực `lease_token`, lên lịch `next_attempt_at` về `PENDING` hoặc chuyển `DEAD` khi hết `max_attempts`.
- **CI Parity (`backend-ci.yaml`):** `expected_migrations: 11`, `expected_rls_tables: 15`.

---

## 3. End-to-End Flow Trace (`New / Modified / Reused`)

| Slice | Step / Symbol | File | Change Type | Role in Flow |
|---|---|---|---|---|
| Slice 3 | `GitHubWebhookSecurityConfig` | `infrastructure/api-gateway/.../config/GitHubWebhookSecurityConfig.java` | `New` | Opt-in anonymous Gateway chain (`@Order(-2)`) cho `POST /integrations/github/webhooks` |
| Slice 3 | `s02-post-api-068-webhook` | `infrastructure/api-gateway/src/main/resources/application.yaml` | `Modified` | Forward `POST /integrations/github/webhooks` sang S02 |
| Slice 3 | `TrustedIdentityHeaderFilter` | `infrastructure/api-gateway/.../filter/TrustedIdentityHeaderFilter.java` | `Reused (Unchanged)` | Gỡ giả mạo identity/tenant headers trước khi forward |
| Slice 3 | `WebhookSecurityConfiguration` / `WebhookDisabledConfiguration` | `backend/repository-integration-service/.../config/` | `New` / `Modified` | Bật/tắt fail-closed endpoint trên S02 |
| Slice 3 | `WebhookDeliveryController.receiveWebhook` | `backend/repository-integration-service/.../controller/WebhookDeliveryController.java` | `New` | Ranh giới HTTP API-068 (concrete `application/json`, raw `InputStream`, `202`, `no-store`, `X-Correlation-ID`) |
| Slice 3 | `WebhookDeliveryServiceImpl.handle` | `backend/repository-integration-service/.../service/impl/WebhookDeliveryServiceImpl.java` | `New` | Điều phối secret, ingress, admission và map lỗi typed RFC 9457 |
| Slice 3 | `WebhookSecretProvider.withSecret` | `backend/repository-integration-service/.../webhook/WebhookSecretProvider.java` | `New` | Đọc file secret ngoài và zero `byte[]` trong `finally` |
| Slice 1 | `WebhookIngressServiceImpl.prepare` | `backend/repository-integration-service/.../service/impl/WebhookIngressServiceImpl.java` | `Modified` | Giới hạn D15 với `WebhookIngressException`, HMAC, truyền `deliveryId`/`event` |
| Slice 1 | `WebhookFoundationImpl.prepare` | `backend/repository-integration-service/.../service/impl/WebhookFoundationImpl.java` | `Modified` | Làm giàu proposal với `RepositoryIdentity` fail-closed từ dữ liệu đã xác thực |
| Slice 1 | `GitHubSourceClient.readPullRequest` | `backend/repository-integration-service/.../client/GitHubSourceClient.java` | `Modified` | Đọc `headRepository.nameWithOwner` cho fork PR |
| Slice 2 | `WebhookAdmissionServiceImpl.admit` | `backend/repository-integration-service/.../service/impl/WebhookAdmissionServiceImpl.java` | `New` | Gom proposal theo tenant dưới deadline còn lại và `TransactionTemplate` |
| Slice 2 | `SourceRequestExecutor.execute` | `backend/repository-integration-service/.../service/impl/SourceRequestExecutor.java` | `Reused (Unchanged)` | Giữ remaining request deadline xuyên suốt admission |
| Slice 2 | `WebhookAdmissionStore.admitTenant` | `backend/repository-integration-service/.../repository/WebhookAdmissionStore.java` | `New` | Lock canonical order, kiểm tra lại parent, dedupe, kiểm tra fence, ghi occurrence + outbox |
| Slice 2 | `SourceRequestDatabase.constrain` | `backend/repository-integration-service/.../repository/SourceRequestDatabase.java` | `Reused (Unchanged)` | Giới hạn `statement_timeout`, `lock_timeout`, `idle_in_transaction_session_timeout` |
| Slice 2 | `EffectiveTriggerPolicyStore.readInTransaction` | `backend/repository-integration-service/.../repository/EffectiveTriggerPolicyStore.java` | `Modified` | Đọc policy trong caller transaction mà không ghi đè timeout của caller |
| Slice 2 | `SourceObservationCore.writeVerifiedWebhook` | `backend/repository-integration-service/.../repository/SourceObservationCore.java` | `Reused (Unchanged)` | Cập nhật `source_target_heads` và tăng `target_generation` |
| Slice 1 | `C1RepositoryEventFactory.build` | `backend/repository-integration-service/.../webhook/C1RepositoryEventFactory.java` | `New` | Dựng và tự kiểm tra payload C1 `RepositorySourceChanged` v1 |
| Slice 1 | `C1Identity` | `backend/repository-integration-service/.../webhook/C1Identity.java` | `Reused (Unchanged)` | Tính `partitionKey`, `semanticFingerprint`, `logicalOccurrenceKey` |
| Slice 4 | `OutboxKafkaConfiguration` | `backend/repository-integration-service/.../config/OutboxKafkaConfiguration.java` | `New` | `KafkaAdmin` auto-create, `KafkaProperties`-backed idempotent producer, `NewTopic` 3 partitions |
| Slice 4 | `OutboxRelayServiceImpl.drainOnce` | `backend/repository-integration-service/.../service/impl/OutboxRelayServiceImpl.java` | `New` | Claim `SKIP LOCKED`, publish Kafka, tách biệt xử lý lỗi DB hậu-ACK, tính backoff |
| Slice 4 | `OutboxRepository` | `backend/repository-integration-service/.../repository/OutboxRepository.java` | `New` | Gọi hàm `SECURITY DEFINER` claim/complete/fail dưới FORCE RLS |
| Slice 4 | `KafkaOutboxPublisher.publish` | `backend/repository-integration-service/.../kafka/KafkaOutboxPublisher.java` | `New` | Gửi `ProducerRecord` kèm headers `eventId`, `correlationId`, `schemaVersion` |

---

## 4. Bằng chứng kiểm thử & Kiểm toán 2 trục (`Verified SHA`: `0f921bc`)

- **Kiểm toán 2 trục (`tientuiteen-review`):** Đã hoàn tất đối chiếu độc lập cả Axis 1 (Standards, Design & Git Integrity) và Axis 2 (Spec, AC, Safety & Test Quality). Các bản vá `6f662b3`, `bdfb47e`, `0f921bc` đã xử lý dứt điểm toàn bộ lỗi `Major` (`KafkaAdmin` 3-partition auto-create, typed `WebhookIngressException` + `UnavailableReason`, fail-closed `RepositoryIdentity`, chuẩn hoá `target_kind`, tách lỗi DB hậu-ACK ở relay, thu hẹp security matcher, mở rộng test AC-1/AC-2/AC-6/Q3).
- **S02 (`repository-integration-service`) trên PostgreSQL 17 sạch + Kafka 4.1.2 Testcontainers:**
  - `.\mvnw.cmd -B -ntp -DreuseForks=false clean verify` -> **`Tests run: 475, Failures: 0, Errors: 0, Skipped: 2`** (chỉ 2 test `GitHubLiveIntegrationTests` bị gate môi trường live) — `BUILD SUCCESS`.
  - Gồm các bộ test LIV-124: `C1RepositoryEventFactoryTests` (`3/3`), `WebhookAdmissionPersistenceTests` (`4/4` — atomic commit, `A->B->A`, rollback fence, lifecycle-only 0 outbox, RLS trên 3 bảng, trigger `trg_repo_event_outbox_immutable` bằng `ld_s02_migrator`, concurrent `SKIP LOCKED`, reclaim expired lease & `LEASE_EXHAUSTED`), `WebhookDeliveryHttpContractTests` (`3/3` — push + fork PR, `DUPLICATE`, `IGNORED`, `401`/`400`/`413` body & headers/`415`/`503` missing secret/`405` `Allow: POST`, RFC 9457 + `no-store` + 0 DB rows, post-commit multi-tenant partial failure + safe retry), `OutboxKafkaRelayIntegrationTests` (`2/2` — `3` partitions qua `AdminClient`, headers, broker outage `PENDING` + byte-exact payload recovery, relay-driven `DEAD`).
  - `psql` CI parity: `repository.flyway_schema_history` = **`11`**, RLS-enabled tables = **`15`**.
- **API Gateway (`infrastructure/api-gateway`):**
  - `.\mvnw.cmd -B -ntp clean verify` -> **`Tests run: 49, Failures: 0, Errors: 0, Skipped: 0`** (`GitHubWebhookRoutingIntegrationTest` `3/3` PASS) — `BUILD SUCCESS`.
- **CI Parity tĩnh:**
  - `openapi_spec_validator` (`6/6` YAML), `python scripts/validate_gateway_openapi.py` (`152` APIs / `127` Gateway routes), `python scripts/validate_liv151_authorization.py`, `python scripts/validate_flow2_c1.py` (`20/20`), `python -m unittest discover -s tests/contracts -p 'test_flow2_c1_contract.py'` (`11/11`), `docker compose --env-file .env.example ... config --quiet` (`6/6` profiles), `git diff --check origin/develop...HEAD` (`0`) đều **PASS**.

### Chạy lại cục bộ (Windows PowerShell)

```powershell
# 1. PostgreSQL 17 cô lập (tránh đụng local .env port 5432)
docker run -d --name liv124-verify-pg -e POSTGRES_DB=livingdocs -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD=postgres -p 127.0.0.1:15432:5432 postgres:17
docker exec -i liv124-verify-pg psql -U postgres -d livingdocs -v ON_ERROR_STOP=1 -c "CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'ci_password'; CREATE ROLE ld_s02_app LOGIN PASSWORD 'ci_password'; GRANT CONNECT ON DATABASE livingdocs TO ld_s02_migrator, ld_s02_app; CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator; GRANT USAGE ON SCHEMA repository TO ld_s02_app;"

# 2. Chạy S02 full verify
cd backend\repository-integration-service
$env:DB_URL='jdbc:postgresql://localhost:15432/livingdocs'; $env:DB_SCHEMA='repository'; $env:DB_USERNAME='ld_s02_app'; $env:DB_PASSWORD='ci_password'; $env:FLYWAY_USERNAME='ld_s02_migrator'; $env:FLYWAY_PASSWORD='ci_password'; $env:SPRING_PROFILES_ACTIVE='db'
.\mvnw.cmd -B -ntp -DreuseForks=false clean verify

# 3. Chạy API Gateway full verify
cd ..\..\infrastructure\api-gateway
.\mvnw.cmd -B -ntp clean verify
```

---

## 5. Giới hạn & Bàn giao cho `LIV-125` (S03 Consumer)

- **Bàn giao cho S03 (`LIV-125`):**
  - Outbox phát lên topic `livingdocs.repository.events.v1` (mặc định 3 partitions) với partition key `v1:<sha256>`, payload JSON chuẩn frozen C1 v1 `RepositorySourceChanged`, và Kafka headers `eventId`, `correlationId`, `schemaVersion`.
  - Relay đảm bảo **at-least-once**: nếu DB `complete()` lỗi sau khi Kafka đã ACK, bản ghi có thể được relay lại sau khi hết lease với cùng `eventId` và `logicalOccurrenceKey` bất biến; consumer S03 cần dedupe theo `eventId` / `logicalOccurrenceKey`.
- **Giới hạn môi trường:**
  - `tests/infrastructure/test_kafka_observability_lab.py` cần package Python `kafka-python` (được cài trong `platform-compose-ci.yaml`, chưa cài sẵn ở Python local).
  - Các flag runtime (`LIVINGDOCS_WEBHOOK_ADMISSION_ENABLED`, `LIVINGDOCS_OUTBOX_ENABLED`, `GATEWAY_GITHUB_WEBHOOK_ENABLED`) giữ mặc định `false` cho tới khi cấp secret file và bật broker Kafka ở môi trường triển khai.
