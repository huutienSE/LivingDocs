# Fresh local setup

These steps are for a new local fixture. Use a named Compose project, an explicitly named PostgreSQL volume, and a private environment file. Read the [Compose runbook](../infrastructure/docker/README.md) for existing databases, TLS, OAuth and GitHub App configuration.

## 1. Prepare source and settings

Check Docker storage before building. Run `docker system df` and check the Docker Desktop disk image limit and usage. On a running installation, check free space inside the database container with `docker compose exec -T postgres df -h /var/lib/postgresql/data` using the existing project configuration. Host free space alone cannot establish Docker VM capacity. If headroom is low, pause the build and review storage with the operator.

```bash
git clone https://github.com/huutienSE/LivingDocs.git
cd LivingDocs
git switch --detach <candidate-sha>
git rev-parse HEAD

cd infrastructure/docker
umask 077
cp .env.example /path/outside/repo/livingdocs-fresh.env
export LD_ENV=/path/outside/repo/livingdocs-fresh.env
export LD_PROJECT=livingdocs-fresh
ld_compose() { docker compose --project-name "$LD_PROJECT" --env-file "$LD_ENV" "$@"; }
```

Reserve unused loopback ports and a unique `POSTGRES_DATA_VOLUME` in the private file. For a new fixture, use the PostgreSQL 17 pgvector image in the sample settings. The existing installation may need a data migration before switching its image. Replace placeholder passwords. Set `S01_OPERATOR_DB_LOGIN` and `S01_OPERATOR_DB_PASSWORD` to fixture-only values for Compose interpolation while the operator profile is inactive. Set up S01 JWT key files and the login pepper using the [S01 runbook](../docs/implementation/authorization/LIV-138-s01-authority-and-testing.md). Point the remaining secret mounts at separate directories outside the repository. A workload registry and caller secrets are required before testing interservice authorization. The registry must limit each caller to the fixture tenant, the intended audience and the required operations.

```bash
ld_compose --profile services --profile gateway --profile platform --profile s05-index config --quiet
docker volume create <unique-volume-from-POSTGRES_DATA_VOLUME>
ld_compose --profile platform up -d --wait postgres redis kafka
```

## 2. Initialize the new database

1. Create the S01, S02 and S04 application and Flyway roles and their schemas using the [role setup in the Compose runbook](../infrastructure/docker/README.md#3-tạo-database-roles-và-schemas-lần-đầu). Use different credentials for runtime and migration. For a blank fixture, follow the S01 bootstrap and HTTP writer role prerequisites in the [S01 runbook](../docs/implementation/authorization/LIV-138-s01-authority-and-testing.md#b-fresh-database-secrets-và-flyway).
2. Provision the S03 schema and S05 database using the isolated PostgreSQL container name shown by `ld_compose ps`. The helper also supports an S05-only pass to add the execution worker role.

```bash
python3 flow2-db-provision.py --container <fixture-postgres-container> \
  --admin-user postgres --env-file "$LD_ENV" --apply
python3 flow2-db-provision.py --container <fixture-postgres-container> \
  --admin-user postgres --env-file "$LD_ENV" --s05-only --s05-execution --apply
ld_compose --profile s05-index run --rm --no-deps s05-flyway
ld_compose --profile s05-index run --rm --no-deps s05-flyway validate
```

For a loopback-only disposable fixture using PostgreSQL without TLS, configure `S05_FLYWAY_URL` and `S05_DB_SSLMODE` for that fixture. Deployed databases require trusted TLS. Check each schema's migration history, RLS flags and runtime role privileges. At candidate `967e960e` the highest migrations are S01 V21, S02 V14, S03 V5, S04 V19 and S05 V2.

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

Check each service’s management health, Gateway rejection of an unauthenticated protected request, and S05 `/health`. Verify that the PostgreSQL, Kafka and Redis containers are healthy. The AI health endpoint also responds with business features disabled. For AI acceptance, verify model names and digests, scoped retrieval and real inference separately. See the [AI environment runbook](../docs/implementation/flow2-phasea-infrastructure-readiness.md).

Verify the parser packaged in S03 without executing repository code. Compare the versions with the S03 Dockerfile and the lockfile in `backend/source-intelligence-service/src/main/js`. At `863dd696` they are Node 24.22.2 and Babel parser 7.29.17.

```bash
ld_compose --profile services exec -T source-intelligence-service /opt/livingdocs/bin/node --version
ld_compose --profile services exec -T source-intelligence-service /opt/livingdocs/bin/node \
  -p 'require("/opt/livingdocs/s03-js/node_modules/@babel/parser/package.json").version'
```

## 4. Run the client and verify a fixture

From the repository root, use `cd frontend && npm ci && npm run dev`. Keep the frontend origin in the Gateway and session allowlists. For the default HTTP cookie settings, open `http://localhost:3000`. S01 allows insecure session cookies only on its built-in local development origins. Use trusted HTTPS and secure cookies for a different browser origin, and configure both origin allowlists consistently.

Use a fresh tenant/workspace for role, authorization and document checks. Run GitHub setup and both Golden Flows with an authorized GitHub App, matching HTTPS callback and webhook URLs, and a repository whose data can safely be used for acceptance. For Flow 2, prepare source links that cover the intended file or method before triggering the event. Record browser, API, PostgreSQL and audit readbacks for the same identifiers.

When finished, stop only your named fixture project. Preserve any evidence or data required for follow-up. Keep raw environments, keys and session output private.
