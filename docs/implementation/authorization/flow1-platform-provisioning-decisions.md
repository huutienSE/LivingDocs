# LIV-191 Platform provisioning decisions

Use the existing local `livingdocs` project. A Platform Admin already authorized in S01 signs in
through the same HTTP login as other users. The Newman collection generates separate requester
accounts and creates request data through API-011. The collection leaves an approved test request
for evidence and closes its rejected test cases. API-015 belongs to the next slice.

## Update S01 and Gateway

Run this from the repository. If the current stack was started with a TLS override, set
`LIV191_TLS_COMPOSE` to the absolute path of that same Compose file before running the block.

```sh
cd infrastructure/docker
set -- -p livingdocs -f compose.yaml
if [ -n "${LIV191_TLS_COMPOSE:-}" ]; then
  set -- "$@" -f "$LIV191_TLS_COMPOSE"
fi
export S01_OPERATOR_DB_LOGIN=config_only S01_OPERATOR_DB_PASSWORD=config_only
docker compose "$@" --profile services --profile gateway config --quiet &&
  docker compose "$@" --profile services --profile gateway up -d --no-deps --build \
    identity-organization-service api-gateway
```

The `config_only` values satisfy Compose interpolation for the unrelated operator profile.
The block rebuilds only S01 and Gateway and keeps the existing PostgreSQL volume.

### Verify Flyway V15

```sh
docker compose -p livingdocs exec -T postgres sh -c \
  'psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' <<'SQL'
SELECT installed_rank, version, description, installed_by, success
FROM identity.flyway_schema_history
ORDER BY installed_rank DESC
LIMIT 3;
SQL
curl -fsS http://127.0.0.1:8081/actuator/health
```

Expect version `15`, installed by the S01 migrator, and `success = t`.

## Run Newman

Run from the repository root. Enter the email/password of an existing Platform Admin when
prompted. The helper prints the path of a private temporary environment and Newman obtains user JWTs.

```sh
liv191_env="$(python3 tests/postman/setup-flow1-platform-provisioning-decisions-env.py)" &&
  test -f "$liv191_env" &&
  npx --offline newman@6.2.3 run \
    tests/postman/flow1-platform-provisioning-decisions.postman_collection.json \
    --environment "$liv191_env" --bail --reporters cli
```

Use `npx --yes newman@6.2.3` if that version is missing from the local npm cache. Keep the
environment private. It contains the Admin password and temporary requester credentials.

## Browser acceptance

Start the local Vite app from the repository root.

```sh
cd frontend
VITE_GATEWAY_URL=http://127.0.0.1:8080 npm run dev -- --host 127.0.0.1
```

Open `http://localhost:3000`. Register a fresh requester at the registration screen, sign in and submit an organization request.
Use a separate browser profile for the Platform Admin. Sign in, open the pending queue, find the
request and reject it with a reason. Refresh the requester view and submit a new request with the same
organization data. The new submission should have a new request ID and appear as Pending alongside
the rejected request. As the Admin, open Onboarding and verify that only own request history is
available there.

## Dependencies for later slices

- API-015 must revalidate requester eligibility in its own transaction. Decide how to close an
  approved request when eligibility changes before provisioning.
- Dedicated Platform administrative Identity lifecycle needs its own policy and changes.
- Reconcile the API-170/171 IDs in the inventory with the existing S04 source-link contracts before
  assigning API IDs to AI settings.
- Track the remaining Platform Administrator capabilities from the proposal separately from the
  provisioning workflow.
