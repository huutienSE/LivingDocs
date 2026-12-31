# Docker Compose runbook

Start with the [fresh setup guide](../../docs/local-setup.md) for a new installation. For an existing stack, use its original project name, private environment file and ordered Compose overlays. Confirm the active Docker context, project labels, named PostgreSQL volume, secret mount paths, TLS trust and free disk space before startup. Never initialize an existing database again.

## Profiles and startup order

Run from `infrastructure/docker`. The examples use the `ld_compose` function from the setup guide. For an existing project, define it with the approved project, env file and overlays first. Inspect status before making changes.

```bash
ld_compose --profile '*' config --quiet
ld_compose --profile '*' ps -a
docker system df
```

| Profile | Purpose |
| --- | --- |
| Base | PostgreSQL with an external named volume |
| platform | Kafka, Redis and S05 API |
| services | S01–S04 and Redis |
| gateway | Public API routing |
| ai | Local Ollama with persistent models |
| s05-index / s05-execution | Index and execution workers. Select the index worker explicitly to avoid starting the Flyway job. |
| observability | Prometheus, PostgreSQL exporter, Grafana and Kafka UI |
| operator | Restricted S01 provisioning CLI |

For an existing, configured installation, start stopped containers in order. Use the original project configuration. The following commands reuse existing containers. Missing containers require separate setup and image checks.

```bash
ld_compose --profile platform start postgres redis kafka
ld_compose --profile platform exec -T postgres pg_isready -d livingdocs
ld_compose --profile platform exec -T redis redis-cli ping
ld_compose --profile platform exec -T kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:19092 --list
```

Wait for dependency health before starting S01, then S02–S04 and the Gateway. For AI, start Ollama and verify models before starting S05 and its workers. Check private TLS bridges and JWKS reachability. Confirm each management endpoint, then monitoring and the browser. See [operator checks](../../docs/operations.md). Avoid starting every profile together. The operator and migration jobs require separate authorization.

## Fresh database roles

**Only for the empty fixture from the setup guide.** Confirm the project and database first. These commands assume the fixture administrator is `postgres`. Open `ld_compose exec postgres psql -U postgres -d livingdocs -v ON_ERROR_STOP=1` and run the following SQL.

```sql
CREATE ROLE ld_s01_app LOGIN;
CREATE ROLE ld_s01_migrator LOGIN;
CREATE ROLE ld_s02_app LOGIN;
CREATE ROLE ld_s02_migrator LOGIN;
CREATE ROLE ld_s04_app LOGIN;
CREATE ROLE ld_s04_migrator LOGIN;

CREATE SCHEMA identity AUTHORIZATION ld_s01_migrator;
CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator;
CREATE SCHEMA document AUTHORIZATION ld_s04_migrator;

GRANT CONNECT ON DATABASE livingdocs TO
    ld_s01_app, ld_s01_migrator,
    ld_s02_app, ld_s02_migrator,
    ld_s04_app, ld_s04_migrator;

GRANT USAGE ON SCHEMA identity TO ld_s01_app;
GRANT USAGE ON SCHEMA repository TO ld_s02_app;
GRANT USAGE ON SCHEMA document TO ld_s04_app;
```

Use the interactive psql `\password` command once for each of the six roles, matching the private application and Flyway settings. Exit psql with `\q`. Prepare both S01 writer groups before Flyway runs.

```bash
ld_compose exec -T postgres psql -U postgres -d livingdocs -v ON_ERROR_STOP=1 < ../database/roles/http-writer-role.sql
ld_compose exec -T postgres psql -U postgres -d livingdocs -v ON_ERROR_STOP=1 < ../database/roles/platform-provisioning-writer-role.sql
```

Return to [database setup](../../docs/local-setup.md#2-initialize-the-new-database) for S03 and S05. Flyway owns schema changes. Never use the administrator as an application login.

## Provisioning and integrations

After S01 migrations, a DBA prepares `../database/roles/provisioner-role.sql`. For a new installation only, register the intended identities. Use `../database/bootstrap/bootstrap-login.sql` to grant a named temporary login, run `../database/bootstrap/bootstrap-platform-admin.sql` once with the approved initial identity and reason, then immediately use `../database/bootstrap/bootstrap-disable.sql`. Enroll individual operators through `../database/operators/operator-enroll.sql` and revoke using `../database/operators/operator-disable.sql`. Keep operator manifests and credentials outside Git. Never repeat bootstrap to repair a login.

For GitHub or Google sign-in, use `compose.yaml` as the first `-f` file, then `overrides/oauth-github.yaml` or `overrides/oauth-google.yaml`. Check the OAuth Compose overlay, trusted HTTPS origin, callback registration, session cookie and allowed origins together. GitHub App webhooks use a separate signed delivery to `/integrations/github/webhooks`. Expose only the approved route. Keep data stores, Ollama and management ports private. Diagnose delivery with status and correlation ID, without recording headers or payloads.

For the optional standalone API reference, run `docker compose -f overrides/swagger-ui.yaml config --quiet` from this directory before starting it. Its read-only specs mount resolves relative to the override file.

If migrations fail, check role memberships, schema ownership, extension availability and checksums before retrying. If Kafka cannot write, check VM storage and broker logs before recovery. Preserve all volumes and offsets. See [monitoring](../monitoring/README.md) and [release packaging](../../docs/deployment.md).
