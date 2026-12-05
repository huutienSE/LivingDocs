# Flow 2 Sprint 4 — F2A infrastructure readiness

One `infrastructure/docker/compose.yaml` hosts Kafka KRaft, Redis, S05, PostgreSQL
17/pgvector 0.8.7, and opt-in Ollama (`ai` profile). This phase covers
infrastructure foundation, isolation, and automated verification — not RAG,
C1–C3 contracts, or Flow 2 business E2E.

## 1. Infrastructure HLD & database ownership

- **PostgreSQL 17 (`pgvector/pgvector` 0.8.7):** shared cluster on `postgres:5432`
  with external persistent volume (`POSTGRES_DATA_VOLUME`, `livingdocs_postgres_data`
  for fresh installs; `livingdocs_f2a_cutover_data` on the Owner's cutover host).
- **Database ownership & isolation:**
  - `livingdocs`: Flow 1 (`identity` owned by `ld_s01_migrator`, `repository`
    owned by `ld_s02_migrator`, `document` owned by `ld_s04_migrator`) and S03
    (`intelligence` owned by `ld_s03_migrator`, read/write runtime via `ld_s03_app`).
  - `livingdocs_ai`: owned by `ld_s05_migrator`, schema `ai` owned by
    `ld_s05_migrator`, runtime role `ld_s05_app` (`USAGE` only, no `CREATE`),
    extension `vector` `0.8.7`.
  - `CONNECT` on both `livingdocs` and `livingdocs_ai` is revoked from `PUBLIC`.
    S01 operator/bootstrap logins inherit `CONNECT` on `livingdocs` through S01's
    canonical `NOLOGIN` group roles (`ld_s01_provisioner`, `ld_s01_bootstrap`)
    without hardcoding operator names in Flow 2 scripts.
- **Kafka KRaft (`apache/kafka:4.1.2`):** single-node local broker (`kafka:19092`
  internal, `127.0.0.1:9092` host) backed by `kafka_data`.
- **Redis (`redis:8.2-alpine`):** stateless local cache (`127.0.0.1:6379`).
- **S05 (`ai-service`, FastAPI):** `127.0.0.1:8000` (`/health`, `/openapi.json`,
  `/metrics`), configured with `OLLAMA_BASE_URL=http://ollama:11434` and
  `VECTOR_DB_*` targeting `livingdocs_ai`.
- **Ollama (`ai` profile):** `127.0.0.1:11434`, persistent `livingdocs_phasea_ollama`
  volume holding `bge-m3` (1024-dim embeddings) and `qwen2.5-coder:7b-instruct`.

## 2. Safety and prerequisites

- Docker Desktop: reserve at least 8 GB RAM and verify free VM disk before
  pulling models, backups, or restore.
- Stop any isolated rehearsal database and one-off S02/S04 containers before
  checking the full Compose stack. Keep their volumes for review. The local
  verifier unloads BGE-M3 after embedding and Qwen after structured output so
  the two models do not remain resident together on an 8 GB Docker VM.
- Python 3.10+ (standard library only for `flow2-db-provision.py` and
  `test_flow2_infrastructure.py`) and Docker Compose v2.
- Keep `infrastructure/docker/.env` private. On an existing machine, **never copy
  `.env.example` over `.env`**; keep the original PostgreSQL user, password, and
  volume until restore verification succeeds.
- PostgreSQL volume is `external: true`. Compose refuses an unknown volume name
  instead of silently initializing an empty DB. Never use `down -v`, volume
  prune, `--remove-orphans`, or run unapproved Flyway migrations on the shared DB.
- Backups contain role password hashes and business data: keep them outside
  Git, mode `700` directory / `600` files, on non-synchronized private storage.
  Never print or commit their contents. The original `livingdocs_postgres_data`
  volume remains the rollback boundary.
- `s01-provisioner` interpolates `S01_OPERATOR_DB_LOGIN` and
  `S01_OPERATOR_DB_PASSWORD` even when profile `operator` is inactive. Set both
  to `config_only` in shell env only for Compose config/up; never run profile
  `operator` with these placeholder values.

## 3. Fresh installation & model setup

### macOS zsh

From `infrastructure/docker`. Set private passwords in `.env` (`FLOW2_S03_*`,
`FLOW2_S05_*`, `POSTGRES_PASSWORD`, and S01/S02/S04 passwords). `flow2-db-provision.py`
prompts securely if a new role password variable is unset and never rotates
existing role passwords.

```zsh
cd infrastructure/docker
test -f .env || cp .env.example .env
nano .env
docker volume create livingdocs_postgres_data
export S01_OPERATOR_DB_LOGIN=config_only S01_OPERATOR_DB_PASSWORD=config_only
docker compose --profile platform --profile ai config --quiet
docker compose --profile platform --profile ai up -d --build --wait postgres kafka redis ai-service ollama
python3 flow2-db-provision.py --admin-user postgres --env-file .env --apply
python3 flow2-db-provision.py --admin-user postgres --env-file .env --apply
docker exec livingdocs-ollama-1 ollama pull bge-m3
docker exec livingdocs-ollama-1 ollama pull qwen2.5-coder:7b-instruct
```

### Windows PowerShell

Run from `infrastructure/docker` (Python 3.10+ on `PATH`; runtime **NOT RUN** locally):

```powershell
Set-Location infrastructure/docker
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
notepad .env
docker volume create livingdocs_postgres_data
$env:S01_OPERATOR_DB_LOGIN = 'config_only'
$env:S01_OPERATOR_DB_PASSWORD = 'config_only'
docker compose --profile platform --profile ai config --quiet
docker compose --profile platform --profile ai up -d --build --wait postgres kafka redis ai-service ollama
python flow2-db-provision.py --admin-user postgres --env-file .env --apply
python flow2-db-provision.py --admin-user postgres --env-file .env --apply
docker exec livingdocs-ollama-1 ollama pull bge-m3
docker exec livingdocs-ollama-1 ollama pull qwen2.5-coder:7b-instruct
```

Expected: Compose exits 0, PostgreSQL healthy, `flow2-db-provision.py --apply`
is idempotent on rerun (preflights PostgreSQL 17+, `livingdocs` existence, and
`vector` `0.8.7` availability before any mutation), and `ollama list` shows both
models.

## 4. Existing installation — controlled upgrade & rollback

The Owner's original `livingdocs_postgres_data` (`postgres:17`, PostgreSQL
17.11/Trixie) is preserved untouched. The cutover target is pinned to
`pgvector/pgvector@sha256:89947206f52eac3a9df9b663df7e76987cbdc623be6576b3a524953d568700d7`
(PostgreSQL 17.12/Trixie, ARM64 locally) on volume `livingdocs_f2a_cutover_data`.

Isolated rehearsal example from `infrastructure/docker` (replace candidate
names if already used; never run `--restore-dir` against a populated volume):

**macOS zsh:**

```zsh
f2a_backup_dir="$HOME/.livingdocs-private-backups/f2a-rehearsal-$(date +%Y%m%d-%H%M%S)"
python3 flow2-db-provision.py --admin-user livingdocs_admin --backup-dir "$f2a_backup_dir"
python3 flow2-db-provision.py --env-file .env --candidate-env-out "$f2a_backup_dir/candidate.env"
docker volume create livingdocs_f2a_rehearsal_data
docker run -d --name livingdocs-f2a-rehearsal --env-file "$f2a_backup_dir/candidate.env" --mount source=livingdocs_f2a_rehearsal_data,target=/var/lib/postgresql/data 'pgvector/pgvector@sha256:89947206f52eac3a9df9b663df7e76987cbdc623be6576b3a524953d568700d7'
docker exec livingdocs-f2a-rehearsal pg_isready -U livingdocs_admin -d postgres
python3 flow2-db-provision.py --container livingdocs-f2a-rehearsal --admin-user livingdocs_admin --restore-dir "$f2a_backup_dir"
python3 flow2-db-provision.py --container livingdocs-f2a-rehearsal --admin-user livingdocs_admin --env-file .env --apply
```

**Windows PowerShell** (**NOT RUN** locally):

```powershell
$f2aBackupDir = Join-Path $HOME ('.livingdocs-private-backups/f2a-rehearsal-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
python flow2-db-provision.py --admin-user livingdocs_admin --backup-dir $f2aBackupDir
python flow2-db-provision.py --env-file .env --candidate-env-out (Join-Path $f2aBackupDir 'candidate.env')
docker volume create livingdocs_f2a_rehearsal_data
docker run -d --name livingdocs-f2a-rehearsal --env-file (Join-Path $f2aBackupDir 'candidate.env') --mount 'source=livingdocs_f2a_rehearsal_data,target=/var/lib/postgresql/data' 'pgvector/pgvector@sha256:89947206f52eac3a9df9b663df7e76987cbdc623be6576b3a524953d568700d7'
docker exec livingdocs-f2a-rehearsal pg_isready -U livingdocs_admin -d postgres
python flow2-db-provision.py --container livingdocs-f2a-rehearsal --admin-user livingdocs_admin --restore-dir $f2aBackupDir
python flow2-db-provision.py --container livingdocs-f2a-rehearsal --admin-user livingdocs_admin --env-file .env --apply
```

Cutover procedure summary:
1. Quiesce all writers (`pg_stat_activity` clean) and inventory DBs, roles,
   memberships, grants, RLS policies, Flyway history, and locale.
2. Back up with `--backup-dir` (SHA-256 manifest, `pg_restore -l` verified, mode
   `700`/`600` outside Git).
3. Restore to a fresh `pgvector` candidate container with `--restore-dir`
   (preflights `vector` `0.8.7` and empty target before restoring).
4. Verify parity of row counts, data hashes, owners, constraints, RLS,
   memberships, and Flyway history; then run `flow2-db-provision.py --apply`.
5. Update private `.env` (`POSTGRES_IMAGE`, `POSTGRES_DATA_VOLUME`, S05 app DB
   vars), recreate `postgres` with `docker compose up -d --no-deps --wait postgres`,
   inspect the mounted volume and image digest, and run the automated
   verification suite before starting application writers.

**Rollback (before any business writes on the new volume):** stop the new
`postgres` container, restore the saved private `.env`, run
`docker compose up -d --no-deps --wait postgres`, and verify it mounts the
original volume. After business writes occur, reconcile data first; never
silently switch back.

## 5. Automated verification (Local & CI)

Official verification uses reusable SQL assertions and the Python runner rather
than ad-hoc manual commands:

- [tests/infrastructure/verify-flow2-db.sql](../../tests/infrastructure/verify-flow2-db.sql):
  read-only PostgreSQL assertions (`ON_ERROR_STOP=1`) verifying DB/schema
  ownership, least-privilege role flags, cross-DB/cross-schema isolation,
  S01 group-role operator policy (`ld_s01_provisioner`, `ld_s01_bootstrap`),
  Flyway history consistency, and `vector` `0.8.7`.
- [tests/infrastructure/verify-flow2-vector.sql](../../tests/infrastructure/verify-flow2-vector.sql):
  read-only CTE pgvector `0.8.7` + 1024-dim cosine similarity (`1,3,2`) and
  dimension-mismatch negative guard runnable as `ld_s05_app`.
- [tests/infrastructure/test_flow2_infrastructure.py](../../tests/infrastructure/test_flow2_infrastructure.py):
  orchestrates `INF-01`..`INF-11`, authenticated positive/negative connection
  checks, Kafka temp-topic round-trip, Redis `PING`, S05 endpoints, Ollama/JSON
  inference (`local` mode), and sanitized JSON evidence output.

### Local mode (from repository root)

Prerequisites: `postgres`, `kafka`, `redis`, `ai-service`, and `ollama` running
and healthy; `infrastructure/docker/.env` populated with active role passwords
(`FLOW2_S03_DB_PASSWORD`, `FLOW2_S03_FLYWAY_PASSWORD`, `FLOW2_S05_APP_PASSWORD`,
and optionally `FLOW2_S05_MIGRATOR_PASSWORD`).

```zsh
python3 tests/infrastructure/test_flow2_infrastructure.py --mode local
```

Optional flags:
- `--include-kafka-restart`: opt-in broker restart persistence test.
- `--evidence-out /tmp/f2a-evidence.json`: save sanitized JSON evidence outside Git.

Running SQL assertions standalone against a running container:

```zsh
docker exec -i livingdocs-postgres-1 psql -U livingdocs_admin -d postgres -X -v ON_ERROR_STOP=1 < tests/infrastructure/verify-flow2-db.sql
docker exec -i livingdocs-postgres-1 psql -U ld_s05_app -d livingdocs_ai -X -v ON_ERROR_STOP=1 < tests/infrastructure/verify-flow2-vector.sql
```

### CI mode

Used by [`.github/workflows/platform-compose-ci.yaml`](../../.github/workflows/platform-compose-ci.yaml)
against an ephemeral Compose platform stack (`postgres`, `kafka`, `redis`,
`ai-service`, random CI passwords, no Owner volume, no Ollama model pulls):

```bash
python3 tests/infrastructure/test_flow2_infrastructure.py --mode ci --admin-user postgres
```

Expected output differences by mode:
- `--mode local`: `INF-01`..`INF-10` must all `PASS` for exit `0`; `INF-11` may be
  `PASS` or `PARTIAL` (when S02/S04 are stopped or ahead in unapplied source
  migrations).
- `--mode ci`: `INF-01`..`INF-05` and `INF-08`..`INF-10` must `PASS`; `INF-06`,
  `INF-07`, and `INF-11` are explicitly reported `NOT RUN` (excluded by CI mode).

### Troubleshooting runtime commands

```zsh
cd infrastructure/docker
docker compose ps
docker stats --no-stream --format '{{.Name}} {{.MemUsage}}'
docker exec livingdocs-ollama-1 ollama ps
python3 flow2-db-provision.py --admin-user livingdocs_admin --env-file .env
```

## 6. Final gate evidence & known limitations (05/12/2026)

Latest local rerun of `python3 tests/infrastructure/test_flow2_infrastructure.py --mode local`
(PostgreSQL 17.12, volume `livingdocs_f2a_cutover_data`, `Summary: PASS=11 | overall=PASS`):

| Gate | Result | Observed evidence / limitation |
| --- | --- | --- |
| INF-01 | PASS | Validated `default`, `platform`, `platform+ai`, `services+gateway`, and `operator` Compose configs. |
| INF-02 | PASS | PostgreSQL 17.12 healthy on `livingdocs_f2a_cutover_data`; required DBs present; 0 failed Flyway migrations. Pre/post cutover data parity (44 Flow 1 tables + 27 verification tables, 117 indexes, 212 constraints, 43 RLS policies) is inherited from Owner cutover evidence. |
| INF-03 | PASS | Temporary Kafka topic produced, consumed, and deleted cleanly (`--include-kafka-restart` skipped by default; broker restart persistence verified separately during Owner cutover). |
| INF-04 | PASS | Redis `PING` -> `PONG`. |
| INF-05 | PASS | S05 `/health` 200 (`status=ok`), `/openapi.json` valid, `/metrics` exposes `livingdocs_ai_health_requests_total`. |
| INF-06 | PASS | `bge-m3` returned 1024 finite float dimensions and unloaded; `qwen2.5-coder:7b-instruct` returned non-empty generation. |
| INF-07 | PASS | Qwen `format=json` returned parseable `{"status": "ok", "count": 1}` and unloaded; malformed/schema-invalid test payloads rejected. |
| INF-08 | PASS | `verify-flow2-vector.sql` passed as `ld_s05_app` on `livingdocs_ai` (`vector` `0.8.7`, 1024-dim ranking `1,3,2`, mismatch guard passed). |
| INF-09 | PASS | S05 container authenticated as `ld_s05_app` on `livingdocs_ai`; DDL on `ai` and access to `livingdocs` denied; internal Ollama `/api/tags` HTTP 200 (2 models). |
| INF-10 | PASS | `verify-flow2-db.sql` PASS; S03 (`ld_s03_app`, `ld_s03_migrator`) and S05 (`ld_s05_migrator`) authenticated positive/negative tests PASS after resolving local `.env` `ld_s05_migrator` credential mismatch. |
| INF-11 | PASS | Flow 1 DB auth & cross-DB isolation PASS (`S01`, `S02`, `S04`); Flyway `identity` 9/9, `repository` 5/5, `document` 9/9; S01/S02/S04 `/actuator/health` UP and S01 JWKS valid. Authenticated business API regression remains a separate integration test. |

Known non-run / deferred items:
- **Windows PowerShell runtime:** `NOT RUN` (verified on macOS only).
- **Remote GitHub Actions CI:** `NOT RUN` on these updated workflow/script changes until pushed.
- **Business flow scope:** F2A covers infrastructure readiness only; LIV-127 S03 migrations, C1–C3 contracts, RAG, and Golden Flow 2 E2E belong to F2B.
