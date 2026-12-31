# LivingDocs — S05 FastAPI Runtime

## 1. Mục đích

S05 là AI Semantic Processing Service, sử dụng Python 3.12 và FastAPI.

Trong LIV-117, service được container hóa và cung cấp health, OpenAPI, Prometheus metrics. Đây mới là runtime baseline, chưa triển khai LLM, RAG hay xử lý Kafka nghiệp vụ.

## 2. Chạy trực tiếp trên máy

### macOS

Từ thư mục `ai-service`:

```bash
python3.12 -m venv .venv
source .venv/bin/activate
python -m pip install -r requirements.txt
python -m uvicorn app.main:app --host 127.0.0.1 --port 8000
```

### Windows PowerShell

Từ thư mục `ai-service`:

```powershell
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe -m uvicorn app.main:app --host 127.0.0.1 --port 8000
```

## 3. Chạy bằng Docker Compose

Từ thư mục `infrastructure/docker`.

### macOS

```bash
docker compose --profile platform up -d --build --wait
docker compose --profile platform ps
```

### Windows PowerShell

```powershell
docker compose --profile platform up -d --build --wait
docker compose --profile platform ps
```

## 4. Kiểm tra API và metrics

| Endpoint | Mục đích |
|---|---|
| `GET /health` | Health của tiến trình FastAPI |
| `GET /openapi.json` | OpenAPI schema |
| `GET /docs` | Swagger UI |
| `GET /metrics` | Prometheus metrics |

### macOS

```bash
curl -i http://127.0.0.1:8000/health
curl -i http://127.0.0.1:8000/openapi.json
curl -i http://127.0.0.1:8000/metrics
```

### Windows PowerShell

```powershell
curl.exe -i http://127.0.0.1:8000/health
curl.exe -i http://127.0.0.1:8000/openapi.json
curl.exe -i http://127.0.0.1:8000/metrics
```

Health thành công không chứng minh Kafka/Redis đã được tích hợp với S05.

## 5. Giới hạn hiện tại

- Kafka và Redis được cung cấp như các thành phần hạ tầng riêng.
- Chưa có consumer, producer hoặc AI orchestration thực tế.
- Metrics baseline chưa thay thế tracing, dashboard hoặc business observability.
- Không commit `.env`, API keys hoặc secrets.
- Cấu hình local chưa được xem là cấu hình bảo mật staging/production.

**Jira:** LIV-117 — FastAPI, Kafka, Redis baselines and Compose smoke.
## LIV-129 PR1 — Published context

API-162 serves the exact content revision from the current Published S04
version's audit. API-169 durably accepts one pinned document sync or returns
the current receipt for the original client payload and UUID idempotency key.
API-168 reads only requested current document versions and returns bounded
citations and chunks. All three routes are internal. AI execution is a later
capability. The S03 job and Kafka contracts retain their existing boundaries.

The REST app cannot claim cross-tenant jobs. The separately deployed
`s05-index-worker` uses a narrow PostgreSQL claim, revalidates scope and the S04
snapshot, checks the Data Gate before embedding, and commits the pointer,
chunks and terminal receipt in one transaction. Retrieval checks the snapshot
before and after search. Changes racing the last remote check require fresh
authority again at any downstream execution or Draft boundary.

### Provision and start on the existing project

Keep the current Compose project, environment and overlays. Use the current
stack's PostgreSQL host and preserve the S01/S04 service mounts. Supply the S05
app, migrator and worker passwords from a private env file, then run the
following from the repository root. S05 bootstrap is additive and does not
modify existing Flow 1/S03 grants.

~~~sh
python3 infrastructure/database/provision.py --s05-only --env-file /path/to/private.env --apply
# In the existing Compose context, with the private environment and current overlays:
docker compose --profile s05-index run --rm --no-deps s05-flyway
docker compose --profile s05-index run --rm --no-deps s05-flyway validate
docker compose --profile platform --profile s05-index up -d --no-deps ai-service s05-index-worker
curl -fsS http://127.0.0.1:8000/ready
~~~

Enable `S05_INDEX_ENABLED`. Configure S01 issuer, token base URL, JWKS URL,
S04 base URL and the Ollama base URL. Pin `S05_BGE_MODEL_DIGEST` to the full
digest of `bge-m3:latest` in Ollama's `/api/tags`. Register only
`ai:index-sync` and `ai:context:retrieve` for the S03 caller to S05 and
`document-context:read` for S05 to S04, under the intended tenant scopes.
Mount `s05.secret` privately, read-only. The local profile may set
`S05_LOCAL_HTTP_ALLOWED=true`, `S05_DB_SSLMODE=disable` and a local Flyway URL.
For a TLS environment, keep the HTTP flag false, configure verified HTTPS for
identity/JWKS/S04/provider, the CA trust mounts and a hostname-verifying
PostgreSQL/Flyway URL. The repository stores no workload secrets.

The same-key request reads status without selecting a newer Published version.
Use a fresh key for a different requested version. During S04 or S01 outages,
retrieval fails closed. A dependency timeout is not an authoritative tombstone.
The Data Gate rejects known sensitive patterns and unsupported input. It is not
a general classifier for arbitrary PII or an approval to send outside Ollama.

### Verification

Run `python -m unittest discover -s tests -v` from `ai-service`. The PostgreSQL
suite is opt-in and must target an isolated migrated database. For the live
Newman suite, use a repo-bound document published through Flow 1 and the matching
workload secrets. Generate the private environment from the repository root. Set `LIVINGDOCS_FIXTURE_POSTGRES` to the isolated fixture container. The helper performs read-only SQL. Check the endpoint values in the generated environment before running Newman.

~~~sh
collection=$(python3 -B tests/postman/run.py export --module ai --function "Context index")
python3 -B tests/postman/run.py prepare --profile context-index --allow-live \
  --document-id "$LIV129_DOCUMENT_ID" --version-id "$LIV129_VERSION_ID" \
  --s03-secret-file "$LIV129_S03_SECRET_PATH" --s05-secret-file "$LIV129_S05_SECRET_PATH" \
  --output /private/tmp/liv129.private.postman_environment.json
npx --yes newman@6.2.1 run "$collection" \
  -e /private/tmp/liv129.private.postman_environment.json \
  --folder "Real Published positive" --bail
npx --yes newman@6.2.1 run "$collection" \
  -e /private/tmp/liv129.private.postman_environment.json \
  --folder "Runtime security and Data Gate"
~~~

Use a private path per run. The security folder can also use an older
repo-bound Published fixture to verify wire-level auth and Data Gate behavior.
Only a positive run with verified provenance proves indexing and retrieval.

## LIV-129 PR2 — Durable LLM executions

S03 allocates a C3 `executionId` and key before sending an authenticated request.
S05 commits the intent in PostgreSQL and the execution worker claims it separately.
The API and worker reuse verified S04 Published snapshots, the PR1 BGE-M3 index
and Data Gate. Ollama serves the pinned local Qwen2.5-Coder instruct model over
`/api/chat` with a JSON Schema, a bounded context and no tools. Review and Candidate
admission remain independent.

| API | Operation | Contract |
| --- | --- | --- |
| 164 | `POST /internal/v1/ai/executions` | Durable `202`; terminal exact replay `200`; conflicting ID/key/logical attempt `409` |
| 165 | `GET /internal/v1/ai/executions/{executionId}` | Scoped status and safe reason codes |
| 166 | `GET /internal/v1/ai/executions/{executionId}/result` | `200` for verified `SUCCEEDED` or typed `INCONCLUSIVE`; `409` pending or unavailable |
| 167 | `POST /internal/v1/ai/executions/{executionId}/cancel` | Scoped idempotent cancellation; completion wins if already committed |

### LIV-130 caller handoff

- Persist the exact original C3 request, including stable execution UUID, task
  kind, S03 attempt, absolute UTC deadline and provider-attempt budget
  (1–4), before API-164. Scope the derived key to the logical S03 job, attempt,
  task and source revision. On ambiguous HTTP completion, obtain a scoped
  API-165 token and look up the original ID before replaying the same POST.
- Resolve the source via C2. For PRs preserve the GitHub PR base and the actual
  comparison SHA separately. Map evidence with before/after values and exact
  path, symbol, facet, side SHA and location where available. Supply only
  deterministic Java facts that S03 can attribute to the same job/attempt.
- Set exact Published document/version, source binding SHA, source-link binding
  and claim reference per candidate. The Published SHA can precede the current
  source head. `INDEX_SYNC_REQUIRED` signals a missing current PR1 index. LIV-130
  can submit API-169 and admit fresh work once indexing succeeds and the
  caller still has deadline/budget. Terminal replays do not rebind to new context.
- S05 owns retries of a logical execution. Use remaining shared budget and
  deadline across any later S03 attempt. Transport retries reuse the original
  execution. PostgreSQL leases prevent duplicate committed results, even if a
  provider request was already sent before a crash or cancellation.
- Recheck C2 head/comparison, target generation, config/policy revisions, current
  S03 attempt, evidence and workflow policy before using a result. S05 validates
  S01/S04 currentness around inference and on result access. These are separate
  service boundaries.
- A proposed replacement pins the exact base version, content revision and hash,
  one unambiguous section path and its base chunk ordinal/ID and section hash.
  Each proposed change must be reproducible by replacing a single cited old
  value with the verified new value. Unsupported edits are omitted.
  LIV-130 should verify that section against the authoritative base before
  applying text. Score each candidate with `ld-dec-020-v1` after all mandatory
  claims and citations pass: `0.55 * grounding coverage + 0.30 * mean cited cosine
  similarity + 0.15 * model self-score`. Normalize each cited similarity with
  `clamp(1 - cosine_distance, 0, 1)`. Grounding coverage counts verified source
  values and exact document quotations; v1 requires complete mandatory coverage.
  Missing, invalid or unsupported inputs remain `NOT_EVALUATED`. HIGH starts
  at 0.85, MEDIUM at 0.60, LOW stays manual. MEDIUM needs attention. A confidence
  band alone does not make a result eligible for a Controlled Draft. LIV-130
  also needs a verified replacement, current authority and an eligible workflow
  policy. The score supports human review and has not been calibrated as a
  probability of correctness.

### Local configuration and migration

1. Back up the existing `livingdocs` and `livingdocs_ai` databases. Preserve the
   existing Compose project, overlays, volumes and secret files.
2. Use Java 21 and the existing S01 configuration to apply V21 when upgrading
   V20. Add the four `ai:execution:create/status/result/cancel` workload
   operations to the approved local `s03` registry entry. S01 issues an exact
   method/path token for each, including the concrete UUID for item routes.
   Retain the `s05` document-context grant and PR1 workload operations.
3. Provision the execution login with
   `python3 infrastructure/database/provision.py --s05-only --s05-execution --apply --env-file <private-env>`.
   Supply a new private `FLOW2_S05_EXECUTION_WORKER_PASSWORD`. Existing login
   passwords are preserved. Run the existing Compose wrapper with
   `run --rm --no-deps s05-flyway migrate` and then `validate`.
4. Use `S05_EXECUTION_ENABLED=true`, `S05_INDEX_ENABLED=true`,
   `S05_EXECUTION_MAX_SECONDS=300`, and `S05_LLM_MODEL_DIGEST` set to the full
   digest matched by the approved `qwen2.5-coder:7b-instruct` tag in local Ollama.
   Build `ai-service` and enable one `s05-execution-worker` using the
   `s05-execution` profile. Ollama defaults to one loaded model and one parallel
   request, and execution requests release Qwen after inference. Qwen cold start
   and memory use depend on hardware. The local target is a 300 s execution
   maximum, a 240 s worker lease and one concurrent generation. Count queue wait
   against the absolute caller deadline. Poll API-165 after 2 s, increasing
   to 5–10 s, and reuse the stable execution UUID until terminal or deadline.
   Use provider wall time plus optional load, prompt evaluation, generation and
   token telemetry when estimating the shared budget. Production requires verified TLS.
5. Check S05 `/ready`, Flyway histories and worker metrics. `S05_LOCAL_HTTP_ALLOWED=true`
   is for the approved loopback/local Compose test profile.

Keep credentials local. Newman requires a real scoped C3 request JSON and a
separate private environment. Start the full sequence before its pinned deadline.

```bash
collection=$(python3 -B tests/postman/run.py export --module ai --function "Execution")
python3 -B tests/postman/run.py prepare --profile execution --allow-live \
  --request /path/to/private-c3-request.json \
  --s03-secret-file /path/to/s03.secret \
  --model-digest "$APPROVED_MODEL_DIGEST" \
  --output /path/to/PRIVATE.execution.postman_environment.json
newman run "$collection" \
  -e /path/to/PRIVATE.execution.postman_environment.json \
  --folder "C3 execution lifecycle" --folder "Cancellation and isolation" \
  --delay-request 1500 --bail
```

The defaults require a completed scoped S03 job with exact version mapping.
Use `--synthetic-smoke --expected-outcome INCONCLUSIVE` only for independent contract smoke; it is not real-source evidence.

When a worker stops, a later claim recovers its expired lease within the same
execution. After deadline/budget exhaustion the row retains the safe terminal
reason. Use the execution UUID and correlation ID to identify the failure and
diagnose runtime/authority before an explicitly authorized new S03 attempt.
Do not reset the queue or edit terminal rows to get another attempt.
