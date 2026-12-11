# LIV-194 · Flow 1 — Basic Platform Administration

## Contract handoff for Nhân

All paths use `/api/v1/platform`. Fetch `GET /api/v1/users/me/access-context` and use `platformAuthority.permissions` to show controls. S01 checks current authority for every operation. An empty Platform projection means the Platform shell is unavailable.

| API | Operation | Permission |
| --- | --- | --- |
| 173 | `GET /overview` | `PLATFORM_OVERVIEW_READ` |
| 174 | `GET /tenants?status=ACTIVE&q=prefix&size=20` | `PLATFORM_TENANT_READ` |
| 175 | `GET /tenants/{tenantId}` | `PLATFORM_TENANT_READ` |
| 176 | `PUT /tenants/{tenantId}/status` | `PLATFORM_TENANT_LIFECYCLE_MANAGE` |
| 177 | `GET /identities?status=ACTIVE&email=exact@example.test&size=20` | `PLATFORM_IDENTITY_READ` |
| 178 | `GET /identities/{identityId}` | `PLATFORM_IDENTITY_READ` |
| 179 | `PUT /identities/{identityId}/status` | `PLATFORM_IDENTITY_LIFECYCLE_MANAGE` |
| 180 | `PUT /identities/{identityId}/platform-admin` | `PLATFORM_ADMIN_MANAGE` |
| 181 | `GET /s01/audit-events?action=TENANT_SUSPENDED&targetKind=TENANT&targetId={tenantId}&size=20` | `PLATFORM_AUDIT_READ` |

Successful responses contain `code`, `message` and `data`. All administration responses use `Cache-Control: no-store`. Identity directory items use `emailMasked`. A detail response includes `email`, `activeTenantId`, `platformAdminAssigned` and `version`. `OTHER_INACTIVE` denotes a historical status outside the two lifecycle values.

A page is `{"items":[...],"nextCursor":"..."}`. Pass the opaque cursor with the same filters for the next page. Reset it when filters change. Default size is 20, maximum 100. Audit filters include `action`, `actorIdentityId`, `targetKind`, `targetId`, `from` and `to`. The audit window defaults to the previous 30 days and each query supports up to 90 days. The cursor preserves the default audit window and includes a source discriminator. `API-181` covers S01 administrative events.

Load the detail before opening a confirmation. Send exactly the fields shown for the chosen action.

| Action | Example JSON body | Response `data` |
| --- | --- | --- |
| Suspend Tenant | `{"status":"SUSPENDED","expectedAuthzRevision":5,"reason":"Verified suspension request"}` | `tenantId`, `status`, `authzRevision` |
| Enable Identity | `{"status":"ACTIVE","expectedVersion":1,"reason":"Account eligibility restored"}` | `identityId`, `status`, `version` |
| Revoke Platform Admin | `{"assigned":false,"expectedVersion":1,"reason":"Approved admin access removal"}` | `identityId`, `platformAdminAssigned`, `version`, `platformAuthzRevision` |

| Result | UI behavior |
| --- | --- |
| `200` | Reload detail, directory and audit. Same-state requests with the current version leave version and audit unchanged. |
| `400` | Show safe validation feedback. Reason must have 8–500 characters after trimming. |
| `401 ACCESS_TOKEN_REVOKED` | Clear the old local session and sign in again. |
| `403 PLATFORM_PERMISSION_REQUIRED` | Refresh access context and update visible actions. |
| `403 TENANT_INACTIVE` | Show suspended Tenant state. Preserve the distinction from an account with no Tenant. |
| `404 PLATFORM_TARGET_NOT_FOUND` | Return to the directory. |
| `409 STALE_VERSION` | Reload detail and ask the operator to confirm against the updated state. |
| `409 LAST_ELIGIBLE_TENANT_OWNER` / `LAST_EFFECTIVE_PLATFORM_ADMIN` | Show continuity conflict. Replacement authority must exist before retry. |
| `409 PLATFORM_SELF_ACTION_FORBIDDEN` / `PLATFORM_TARGET_INELIGIBLE` / `PLATFORM_ADMIN_REVOCATION_REQUIRED` | Show the business reason. Revoke an administrative assignment before disabling that Identity. |
| `503 AUTHORITY_UNAVAILABLE` | Show service unavailable. Read detail before retrying a mutation whose outcome is uncertain. |

Suspension preserves memberships and sessions. Reactivation restores effective authority only where eligibility and repository binding still pass. Disable revokes all refresh sessions in the S01 transaction. Enable requires a new login. Old JWTs stay invalid at S01 lifecycle-aware boundaries, including API-038 and API-039. Services or routes that only validate signature and expiry retain the existing JWT expiry boundary. Audit events use the verified human actor and correlation ID. Existing Tenant authorization audit/revision hooks retain scoped evidence.

## Upgrade the existing stack

Run from the LivingDocs checkout on macOS/Linux. Use the Compose file list from the running S01 container to preserve environment-specific overrides, including TLS.

```bash
cd infrastructure/docker
export S01_OPERATOR_DB_LOGIN=config_only S01_OPERATOR_DB_PASSWORD=config_only

liv194_s01="$(docker compose -p livingdocs --profile services ps -q identity-organization-service)"
liv194_files="$(docker inspect --format '{{ index .Config.Labels "com.docker.compose.project.config_files" }}' "$liv194_s01")" &&
  test -n "$liv194_files" &&
  export COMPOSE_FILE="${liv194_files//,/:}" &&
  docker compose -p livingdocs --profile services --profile gateway config --quiet &&
  docker compose -p livingdocs --profile services --profile gateway up -d --build --no-deps \
    identity-organization-service api-gateway
```

V17 uses the existing migrator and adds no Compose role prerequisites. From the same directory, read Flyway evidence after S01 starts.

```bash
docker compose -p livingdocs exec -T postgres sh -c \
  'psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' <<'SQL'
SELECT version, installed_by, success FROM identity.flyway_schema_history
WHERE version IN ('16','17') ORDER BY installed_rank;
SQL
```

Expect V17 installed by `ld_s01_migrator` with `success=t`. If rollout fails after a lifecycle mutation, restore service by a forward fix. A binary that predates V17 lacks the token epoch checks.

## Newman acceptance

From the repository root, enter the existing Platform Admin's credentials when prompted. The private environment contains fresh fixture emails and keys. The collection exercises provisioning, lifecycle, session revocation, disposable Admin assignment/revocation and audit through the running Gateway.

```bash
liv194_env="$(python3 tests/postman/setup-flow1-platform-administration-env.py)" &&
  npx --offline newman@6.2.3 run \
    tests/postman/flow1-platform-administration.postman_collection.json \
    --environment "$liv194_env" --bail --reporters cli
```

When Newman is not cached, use `npx --yes` in place of `npx --offline`. A private existing Admin environment can be passed with `--admin-environment`. Use a fresh environment for each run. The collection changes only identities and a Tenant created for the current acceptance run. Keep the environment outside Git.
