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

Reserve unused loopback ports and a unique `POSTGRES_DATA_VOLUME` in the private file. For a new fixture, use the PostgreSQL 17 pgvector image in the sample settings. The existing installation may need a data migration before switching its image. Replace placeholder passwords. Set `S01_OPERATOR_DB_LOGIN` and `S01_OPERATOR_DB_PASSWORD` to fixture-only values for Compose interpolation while the operator profile is inactive. Set up S01 JWT key files and the login pepper using the [S01 runbook](../docs/implementation/authorization/LIV-138-s01-authority-and-testing.md). Point the remaining secret mounts at separate directories outside the repository. A workload registry and caller secrets are required before testing interservice authorization. The registry must limit each caller to the fixture tenant, the intended audience and the required operations.

```bash
ld_compose --profile services --profile gateway --profile platform --profile s05-index config --quiet
# Choose a new POSTGRES_DATA_VOLUME beginning with livingdocs-fresh-.
fixture_volume=$(ld_compose --profile platform config --format json | python3 -c 'import json,sys; print(json.load(sys.stdin)["volumes"]["postgres_data"]["name"])') || exit 1
[[ "$fixture_volume" == livingdocs-fresh-* ]] || exit 1
docker volume inspect "$fixture_volume" >/dev/null 2>&1 && exit 1
docker volume create "$fixture_volume" || exit 1
ld_compose --profile platform up -d --wait postgres redis kafka
```

## 2. Initialize the new database

1. Create the S01, S02 and S04 application and Flyway roles and their schemas using the [role setup in the Compose runbook](../infrastructure/docker/README.md#3-tạo-database-roles-và-schemas-lần-đầu). Use different credentials for runtime and migration. For a blank fixture, follow the S01 bootstrap and HTTP writer role prerequisites in the [S01 runbook](../docs/implementation/authorization/LIV-138-s01-authority-and-testing.md#b-fresh-database-secrets-và-flyway).
2. Provision the S03 schema and S05 database using the isolated PostgreSQL container name shown by `ld_compose ps`. The helper also supports an S05-only pass to add the execution worker role.

```bash
fixture_pg=$(ld_compose ps -q postgres)
test -n "$fixture_pg" && test "$(docker inspect -f '{{ index .Config.Labels "com.docker.compose.project" }}' "$fixture_pg")" = livingdocs-fresh || exit 1
fixture_name=$(docker inspect -f '{{.Name}}' "$fixture_pg")
python3 flow2-db-provision.py --container "${fixture_name#/}" \
  --admin-user postgres --env-file "$LD_ENV" --apply
python3 flow2-db-provision.py --container "${fixture_name#/}" \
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

## Local Core package check

Use Python 3.11.4+ with the tar extraction data filter, Docker Desktop on
Apple Silicon, the `desktop-linux` context,
and Compose with `!override` support. Keep the existing `livingdocs` PostgreSQL
and Ollama containers running for resource checks. Wait for model unload.
Leave at least 10 GiB free in the VM, 2 GiB available RAM and enough host
space for the archive. These are script guards, not platform sizing results.
Keep the private settings from step 1 outside the checkout. Do not use example
credentials for a deployment. The smoke project reads example settings only
for interpolation and never starts database services or workers.

Run from a clean, reviewed checkout. Use a new output directory and compare
HEAD with the approved full SHA. Before integration only, append `--draft` to
the build command to include the three reviewed frontend packaging files from
the worktree. A draft cannot establish final release provenance.

```sh
git rev-parse HEAD
out="$HOME/livingdocs-packages/$(git rev-parse HEAD)"
python3 -B scripts/test_core_release.py
python3 -B scripts/core_release.py build "$out" --apply
python3 -B scripts/core_release.py archive "$out" --apply
(cd "$out" && shasum -a 256 -c SHA256SUMS)
python3 -B scripts/core_release.py verify "$out"
python3 -B scripts/core_release.py up "$out" --apply
python3 -B scripts/core_release.py smoke "$out"
python3 -B scripts/core_release.py stop "$out" --apply
```

The project `livingdocs-rc-check` starts only frontend and Gateway with
`--no-deps --no-build --pull never`. Reserve loopback ports 13000, 18080
and 19091. Keep S01 reachable via Docker Desktop on port 8081 for the
additional route check. Other backends are outside this project. Do not
use this origin for real sessions without reviewing TLS and cookie policy.
Leave the base development project and its volumes intact.

Run the following checks sequentially. The recovery fixture uses tmpfs,
pgvector and Flyway (AMD64 emulation on Apple Silicon). It validates a
logical restore and starts services in sequence. The alert fixture sends
synthetic firing and resolved notifications on an internal Docker network.

```sh
python3 -B scripts/verify_core_recovery.py --images "$out" --apply
python3 -B scripts/verify_core_alert_delivery.py --images "$out" --apply
python3 -B scripts/verify_core_kubernetes.py "$out"
```

The last command renders the manifest. Docker Desktop kind may have a
separate image store. After verifying the archive and confirming the sole
ARM64 node is the local `desktop-control-plane`, load just the two images
if missing. Use a shell with pipefail and check VM headroom first.

```sh
kubectl --context docker-desktop get nodes
docker exec desktop-control-plane ctr -n k8s.io images list -q
gateway=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["images"]["api-gateway"]["ref"])' "$out/manifest.json")
probe=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["images"]["ai-service"]["ref"])' "$out/manifest.json")
docker image save "$gateway" "$probe" | docker exec -i desktop-control-plane ctr -n k8s.io images import --platform linux/arm64 -
```

Append `--apply` to the Kubernetes verification command only on a ready,
single-node `docker-desktop` cluster with local images visible to the node,
the namespace available and private connectivity to S01. The exercise
restarts the Deployment, removes one test Pod and scales the replicas to
zero afterwards. It leaves the namespace for review.

For a compatible previous package with verified local images and an approved
schema comparison, run `python3 -B scripts/core_release.py rollback "$out" --previous "$previous" --apply`.
Repeat smoke checks, then use `up` with the current package to return.
This only changes the stateless pair. Database recovery and document
version rollback are separate operations. Verify the checksum list against
a trusted copy before any archive import.

### Operator checks before a local demo

Run these read-only checks from the repository root on the existing Desktop
stack. The monitoring command expects both S05 workers and the S02 HTTPS
scrape profile. Investigate any mismatch before continuing.

```sh
docker context show
docker ps --filter label=com.docker.compose.project=livingdocs --format '{{.Names}} {{.Status}} {{.Ports}}'
docker system df
docker exec livingdocs-postgres-1 sh -c 'df -h /; grep MemAvailable /proc/meminfo'
docker exec livingdocs-ollama-1 ollama list
docker exec livingdocs-ollama-1 ollama ps
python3 -B scripts/verify_monitoring_runtime.py check --worker s05-index-worker --worker s05-execution-worker --require-s02-https
curl -fsS http://127.0.0.1:9090/api/v1/alertmanagers | python3 -c 'import json,sys; print(len(json.load(sys.stdin)["data"]["activeAlertmanagers"]))'
```

- If disk or memory falls below the packaging guards, defer the build.
  Inspect image and cache usage. Preserve volumes and previous release images.
- Check each TLS endpoint against its expected hostname and trusted CA.
  Record expiry without logging keys. Schedule renewal before expiry and
  retest the callback and workload trust chain after rotation.
- Confirm the approved Qwen and BGE model IDs before a run. On inference
  failure, check worker health, queue age and resource pressure. Preserve the
  job and event identifiers. Do not clear inbox records or replay a completed delivery.
- Zero active Alertmanagers means Prometheus cannot forward alerts through
  Alertmanager. Inspect the release discovery configuration and receiver
  profile before a delivery test. An operator must observe both firing and
  resolved at the intended receiver before relying on notifications.
- Record the reviewed SHA, image IDs, time window, observed failures and
  recovery decision. Keep tokens, headers and tenant data out of the record.
