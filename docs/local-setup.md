# Fresh local setup

These steps are for a new local fixture. Use a named Compose project, an explicitly named PostgreSQL volume, and a private environment file. Read the [Compose runbook](../infrastructure/docker/README.md) for existing databases, TLS, OAuth and GitHub App configuration.

## 1. Prepare source and settings

Check Docker storage before building. Run `docker system df` and check the Docker Desktop disk image limit and usage. On a running installation, check free space inside the database container with `docker compose exec -T postgres df -h /var/lib/postgresql/data` using the existing project configuration. Host free space alone cannot establish Docker VM capacity. If headroom is low, pause the build and review storage with the operator.

Set `LD_CANDIDATE_SHA` to the full reviewed commit ID before cloning.
Choose a new private environment file outside the checkout.

```bash
git clone https://github.com/huutienSE/LivingDocs.git
cd LivingDocs
git switch --detach "${LD_CANDIDATE_SHA:?Set the reviewed SHA}"
test "$(git rev-parse HEAD)" = "$LD_CANDIDATE_SHA" || exit 1

cd infrastructure/docker
umask 077
export LD_ENV="$HOME/livingdocs-fresh.env"
test ! -e "$LD_ENV" && cp -n .env.example "$LD_ENV" || exit 1
export LD_PROJECT=livingdocs-fresh
ld_compose() { docker compose --project-name "$LD_PROJECT" --env-file "$LD_ENV" "$@"; }
```

Stop if another stack occupies a required fixed port. A separate project name cannot isolate a shared host port. Reserve unused loopback ports and a unique `POSTGRES_DATA_VOLUME` in the private file. For a new fixture, use the PostgreSQL 17 pgvector image in the sample settings. The existing installation may need a data migration before switching its image. Replace placeholder passwords. Set `S01_OPERATOR_DB_LOGIN` and `S01_OPERATOR_DB_PASSWORD` to fixture-only values for Compose interpolation while the operator profile is inactive. Set up S01 JWT key files and the login pepper as shown below. Point the remaining secret mounts at separate directories outside the repository. A workload registry and caller secrets are required before testing interservice authorization. The registry must limit each caller to the fixture tenant, the intended audience and the required operations.

```bash
export S01_JWT_SECRETS_DIR="$HOME/livingdocs-fresh-s01"
mkdir -m 700 "$S01_JWT_SECRETS_DIR" || exit 1
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out "$S01_JWT_SECRETS_DIR/s01_jwt_private.pem" || exit 1
openssl pkey -in "$S01_JWT_SECRETS_DIR/s01_jwt_private.pem" -pubout -out "$S01_JWT_SECRETS_DIR/s01_jwt_public.pem" || exit 1
openssl rand 32 > "$S01_JWT_SECRETS_DIR/s01_login_rate_pepper" || exit 1
# Persist this absolute directory in the private env file for later sessions.
# Prepare s01_workloads.json there using the approved fixture identities.
ld_compose --profile '*' config --quiet || exit 1
# Choose a new POSTGRES_DATA_VOLUME beginning with livingdocs-fresh-.
fixture_volume=$(ld_compose --profile platform config --format json | python3 -c 'import json,sys; print(json.load(sys.stdin)["volumes"]["postgres_data"]["name"])') || exit 1
[[ "$fixture_volume" == livingdocs-fresh-* ]] || exit 1
docker volume inspect "$fixture_volume" >/dev/null 2>&1 && exit 1
docker volume create "$fixture_volume" || exit 1
ld_compose --profile platform up -d --wait postgres redis kafka
```

## 2. Initialize the new database

1. Create the S01, S02 and S04 application and Flyway roles and their schemas using the [role setup in the Compose runbook](../infrastructure/docker/README.md#fresh-database-roles). Use different credentials for runtime and migration. Run both writer role scripts before S01 starts. Bootstrap only after migrations.
2. Provision the S03 schema and S05 database using the isolated PostgreSQL container name shown by `ld_compose ps`. The helper also supports an S05-only pass to add the execution worker role.

```bash
fixture_pg=$(ld_compose ps -q postgres)
test -n "$fixture_pg" && test "$(docker inspect -f '{{ index .Config.Labels "com.docker.compose.project" }}' "$fixture_pg")" = livingdocs-fresh || exit 1
fixture_name=$(docker inspect -f '{{.Name}}' "$fixture_pg")
python3 ../database/provision.py --container "${fixture_name#/}" \
  --admin-user postgres --env-file "$LD_ENV" --apply
python3 ../database/provision.py --container "${fixture_name#/}" \
  --admin-user postgres --env-file "$LD_ENV" --s05-only --s05-execution --apply
ld_compose --profile s05-index run --rm --no-deps s05-flyway
ld_compose --profile s05-index run --rm --no-deps s05-flyway validate
```

For a loopback-only disposable fixture using PostgreSQL without TLS, configure `S05_FLYWAY_URL` and `S05_DB_SSLMODE` for that fixture. Deployed databases require trusted TLS. Check each schema's migration history, RLS flags and runtime role privileges. At `6e8b1cc6` the highest migrations are S01 V21, S02 V14, S03 V5, S04 V19 and S05 V2.

## 3. Build and start services

```bash
ld_compose --profile services --profile gateway --profile platform build \
  identity-organization-service repository-integration-service \
  source-intelligence-service document-governance-service api-gateway ai-service
ld_compose --profile services --profile gateway --profile platform up -d --no-build --wait \
  identity-organization-service repository-integration-service \
  source-intelligence-service document-governance-service api-gateway ai-service
ld_compose ps
```

Check each service’s management health, Gateway rejection of an unauthenticated protected request, and S05 `/health`. Verify that the PostgreSQL, Kafka and Redis containers are healthy. The AI health endpoint also responds with business features disabled. For AI acceptance, verify model names and digests, scoped retrieval and real inference separately. See [S05 configuration](../ai-service/README.md).

### AI workers

Before starting workers, configure the private workload credentials, trusted CA, worker database passwords and model digests. Set `S05_INDEX_IMAGE` to the **same image** built for this project's AI service (normally `livingdocs-fresh-ai-service`). Both workers use this setting. Verify the local tag and image ID first to avoid picking up a development image. Enable `S05_INDEX_ENABLED` and `S05_EXECUTION_ENABLED` only for approved fixtures, then recreate the fixture API with those settings if needed.

```bash
ld_compose --profile ai up -d ollama
ld_compose --profile ai exec -T ollama ollama list
```

Provision the reviewed Qwen and BGE-M3 models in this fixture if missing. Confirm the digests and connectivity before running the following command. Keep Ollama private.

```bash
ld_compose --profile platform --profile s05-index --profile s05-execution up -d --no-build --pull never s05-index-worker s05-execution-worker
```

Check both worker metrics, queue progress and a scoped inference separately. A running container alone cannot prove model compatibility.

### S03 parser

Verify the parser packaged in S03 without executing repository code. Compare the versions with the S03 Dockerfile and the lockfile in `backend/source-intelligence-service/src/main/js`. At `6e8b1cc6` they are Node 24.22.2 and Babel parser 7.29.17.

```bash
ld_compose --profile services exec -T source-intelligence-service /opt/livingdocs/bin/node --version
ld_compose --profile services exec -T source-intelligence-service /opt/livingdocs/bin/node \
  -p 'require("/opt/livingdocs/s03-js/node_modules/@babel/parser/package.json").version'
```

## 4. Run the client and verify a fixture

From the repository root, use `cd frontend && npm ci && npm run dev`. Keep the frontend origin in the Gateway and session allowlists. For the default HTTP cookie settings, open `http://localhost:3000`. S01 allows insecure session cookies only on its built-in local development origins. Use trusted HTTPS and secure cookies for a different browser origin, and configure both origin allowlists consistently.

Use a fresh tenant/workspace for role, authorization and document checks. Run GitHub setup and both Golden Flows with an authorized GitHub App, matching HTTPS callback and webhook URLs, and a repository whose data can safely be used for acceptance. For Flow 2, prepare source links that cover the intended file or method before triggering the event. Record browser, API, PostgreSQL and audit readbacks for the same identifiers.

When finished, stop only your named fixture project. Preserve any evidence or data required for follow-up. Keep raw environments, keys and session output private.



Continue with [packaging](deployment.md) or [operator checks](operations.md).
