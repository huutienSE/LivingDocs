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
python3 infrastructure/docker/flow2-db-provision.py --s05-only --env-file /path/to/private.env --apply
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
workload secrets. Generate the private environment from the repository root:

~~~sh
python3 tests/postman/setup-liv129-context-env.py \
  --document-id "$LIV129_DOCUMENT_ID" --version-id "$LIV129_VERSION_ID" \
  --s03-secret-file "$LIV129_S03_SECRET_PATH" --s05-secret-file "$LIV129_S05_SECRET_PATH" \
  --output /private/tmp/liv129.private.postman_environment.json
npx --yes newman@6.2.1 run tests/postman/liv129-s05-context-index.postman_collection.json \
  -e /private/tmp/liv129.private.postman_environment.json \
  --folder "Real Published positive" --bail
npx --yes newman@6.2.1 run tests/postman/liv129-s05-context-index.postman_collection.json \
  -e /private/tmp/liv129.private.postman_environment.json \
  --folder "Runtime security and Data Gate"
~~~

Use a private path per run. The security folder can also use an older
repo-bound Published fixture to verify wire-level auth and Data Gate behavior.
Only a positive run with verified provenance proves indexing and retrieval.
