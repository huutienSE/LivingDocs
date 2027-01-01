# Testing LivingDocs

Read the [Core test strategy](testing/test-strategy.md) for the risks, responsibilities and evidence required for a release. The [test design](testing/test-design.md) explains how to review a partition, reproduce a request and interpret the result.

| Review task | Start here |
| --- | --- |
| Find an operation, input rule or decision | [Functions](../tests/design/core-functions.csv) · [Inputs](../tests/design/core-inputs.csv) · [Decision flows](../tests/design/decision-flows.csv) |
| Inspect one boundary or its equivalence class | [Boundary points](../tests/design/core-boundaries.csv) · [Partitions](../tests/design/equivalence-partitions.csv) |
| Compare a request with the original control | [Controls](../tests/design/nominal-inputs.csv) · [Case matrix](../tests/design/bva-test-matrix.csv) · [Static Postman collection](../tests/postman/collections/boundary-value-analysis.postman_collection.json) |

## Automated checks

Run from the repository root with Python 3.12 and PyYAML. Use the versions in [the Flow 2 requirements](../tests/requirements-flow2.txt) for Kafka and JSON Schema. Full contract discovery also requires an RFC 3339 format checker (tested with `rfc3339-validator` 0.1.4). Without it, the date-time validator can accept invalid publication timestamps. Platform CI selects the C1 contract suite separately. The secret check reads the Git index.

```sh
python3 -B -c 'from jsonschema import FormatChecker; assert "date-time" in FormatChecker().checkers'
python3 -B scripts/check-tracked-secrets.py
python3 -B scripts/test_core_release.py
python3 -B scripts/validate_gateway_openapi.py
python3 -B scripts/validate_liv151_authorization.py
python3 -B scripts/validate_monitoring_dashboards.py
python3 -B scripts/validate_flow2_c1.py
python3 -B -m unittest discover -s tests/contracts
python3 -B -m unittest discover -s tests/infrastructure -p test_ci_test_evidence.py
python3 -B -m unittest discover -s tests/infrastructure -p test_kafka_observability_lab.py
```

- Java modules use `./mvnw -B -ntp clean verify` from each module. Docker is required for database fixtures.
- In `frontend`, run `npm ci`, `npm test`, `npm run typecheck` and `npm run build`.
- In `ai-service`, install the [service dependencies](../ai-service/README.md) and run `python -m unittest discover -s tests -v`. Record the dedicated pgvector phase separately from default discovery.
- CI uses [the Newman runner](../scripts/run_ci_newman.sh). Compare the SHA, run ID, assertions, failures and skip reasons in sanitized results. Avoid double counting repeated test phases.

## Postman acceptance

**Use disposable fixtures.** Registration, publishing, branch changes, grants and recovery scenarios can write data or interrupt a dependency. Never run a whole module against a shared stack. The [ten modules](../tests/postman/collections/) group functions for discovery. Each function retains its own credentials, defaults, hooks, prerequisites and execution order.

From the repository root, use Python 3.12 and Node 24 for the offline checks. The final command prints the path to a private, standalone collection for Postman Desktop or Newman.

```sh
python3 -B -m unittest discover -s tests/postman -p 'test_*.py'
python3 -B tests/postman/run.py bva --case TC-BVA-122-02-11 --dry-run
python3 -B tests/postman/run.py regression --dry-run
python3 -B tests/postman/run.py acceptance --dry-run
python3 -B tests/postman/run.py test --module approval --function "Manager reads" --dry-run
python3 -B tests/postman/run.py export --module repository --function "Tracked branches"
```

### Function index

Choose the exact function label. The optional `--folder` selects one original phase for `test`. With `export` it validates the label and retains the full function so that folder dependencies are available. The browser consent folder is a manual checkpoint with zero requests.

| Module | Functions |
| --- | --- |
| [identity](../tests/postman/collections/identity.postman_collection.json) | Registration, Login, Access context, Internal authorization, OAuth foundation, GitHub login, Google login, Session lifecycle, Registration boundaries |
| [platform](../tests/postman/collections/platform.postman_collection.json) | Platform administration, Provision tenant, Provisioning decisions, Provisioning requests |
| [workspace](../tests/postman/collections/workspace.postman_collection.json) | Grant lifecycle, Grant route smoke, Onboarding administration, Owner reads, Branch authorization |
| [repository](../tests/postman/collections/repository.postman_collection.json) | Source SHA, GitHub authorization, Connect, List connections, Tracked branches |
| [authoring](../tests/postman/collections/authoring.postman_collection.json) | Developer document, Document collections, Submit |
| [review](../tests/postman/collections/review.postman_collection.json) | Review live negatives, Review decisions, Live queue, Review queue, Review context, Review history, Read comments, Create feedback, Minor edits, Staff live integration |
| [approval](../tests/postman/collections/approval.postman_collection.json) | Manager decision history, Manager live, Manager reads, Approval queue boundaries |
| [ai](../tests/postman/collections/ai.postman_collection.json) | Context index, Execution, Controlled draft |
| [flows](../tests/postman/collections/flows.postman_collection.json) | Onboarding and source access, GitHub consent |
| [monitoring](../tests/postman/collections/monitoring.postman_collection.json) | Monitoring acceptance |

### Private environments

Use `python3 -B tests/postman/run.py prepare --profile PROFILE` with the profile options below. The only stdout result is a file path. Use a new private environment for each actor and run. The [public template](../tests/postman/environments/local.postman_environment.json) carries no credentials or tenant IDs. Supply the fixture's actual scope and endpoint values privately. Keep generated files out of source control, synced Postman workspaces and artifacts. Remove your disposable exports when finished.

| Profile | Inputs and side effects |
| --- | --- |
| `register`, `login`, `session` | Local defaults. Session generates synthetic credentials. `session --ci` keeps the same private path handoff. |
| `access-context` | `--baseline` or `--provisioned` with distinct workspace IDs and the existing LIV138 fixture variables. |
| `internal-authorization` | LIV138_PR2 scope and workload files under the configured private directory. Each workload keeps its own credentials. |
| `owner-reads`, `onboarding` | Private Owner input and tenant UUID. Owner reads also require a workspace. These profiles do not create memberships. |
| `platform-requests` | Two fresh synthetic test identities and separate idempotency keys. |
| `provisioning-decisions` | Interactive Admin credentials. Only the isolated GitHub Actions workflow uses `--ci` to register a disposable identity. |
| `provision-tenant`, `platform-admin` | Reuse only the required credentials via `--admin-environment` on the same Gateway. |
| `developer-document` | Optional LIV164 scope IDs and URLs. Fill the three empty credential fields privately. |
| `github-consent` | Requires `--allow-live` and a running Flow 1 fixture. Accepts `--session` and `--context-id`. Complete the browser handoff separately. |
| `context-index`, `execution` | Require `--allow-live`, a new private `--output` outside Git and read-only fixture access. See [AI verification](../ai-service/README.md#verification). |
| `controlled-draft` | Requires `--allow-live`, explicit actor/scope and real S01 credentials. Supply job, head and draft for a positive official readback. |
| `workspace-collections` | Requires `--allow-live` and separate actor logins. `--workspace-id` selects a shared scope. The mutually exclusive `--provision-fixture` creates a tenant and roles and requires a separately approved, disposable gateway on a dedicated port. |

### Running a selection

The CLI requires a real installed Newman executable for HTTP tests. Point each enabled URL at the intended isolated loopback fixture on dedicated ports. Check access, actor, fixture state and endpoint values first. The CLI blocks standard shared service ports. A port alone does not prove isolation.

For example, only on an authorized disposable S01 fixture, prepare a private environment whose `baseUrl` points to that instance. Registration boundaries **creates identities**.

```sh
python3 -B tests/postman/run.py test --module identity --function "Registration boundaries" \
  --isolated --environment "$PRIVATE_REGISTRATION_ENV"
```

For `regression` and `acceptance`, pass `--plan` with a private JSON array. Each step names a single function or one existing fixture runner. A runner can launch containers, change temporary SQL state and stop processes. Review it before authorizing execution. Use `--dry-run` to validate selectors without starting a runner. Real execution also needs `--isolated` and, for runner steps, `--newman-cli` pointing to the Newman JavaScript entry point. Direct functions accept `--newman` for the executable. Never put tokens or passwords in the plan.

```json
[
  {"module": "approval", "function": "Approval queue boundaries", "environment": "/path/to/private-manager.json"},
  {"runner": "queue"}
]
```

Runner names are `submit`, `queue`, `context`, `history`, `comments`, `feedback`, `correction` and `approval`. Each runs the existing integration harness. A failed, partial or skipped step stops later steps. A conditional skip that omits a request is reported as partial coverage of the selection. Summaries contain counts and status only. Acceptance reports external checkpoints separately and returns nonzero for outstanding manual evidence. Verify GF1 in the browser with distinct actors and a published version. GF2 needs a continuous webhook, job, real inference, draft, publication and resolution of the same drift. Preserve prior Owner decisions separately from a new run.

### Boundary values and regression

**For full collection runs**, import the [boundary collection](../tests/postman/collections/boundary-value-analysis.postman_collection.json) and a private copy of the [shared environment](../tests/postman/environments/core-bva.postman_environment.json). Follow the [fixture and import guide](testing/test-design.md#isolated-execution) before sending anything. The 24 operation folders contain 312 reads and 130 writes. The shared environment defaults to READ with isolation unconfirmed. An authorized REGRESSION run uses distinct collision keys. Keep strict single-case evidence separate.

Preview all 442 cases and the seven-sheet report offline. CI validates the design and report logic without sending live requests.

```sh
python3 -B tests/postman/run.py bva --all --dry-run --report "$HOME/LivingDocs-BVA-reports"
```

**For existing regression runs**, the identity and approval modules retain two data-driven templates with 22 and 12 iterations respectively. Count these 34 trials separately from the static cases. The controls, fixtures and covered partitions differ.

Use both endpoints, the two adjacent integers on **each** side, and the midpoint. For a fractional midpoint use both neighboring integers. Deduplicate overlapping values while retaining their labels. Only the selected boundary function receives iteration data. Existing CI selections do not run the additional boundary folders.

| Constraint | Lower neighborhood | Middle | Upper neighborhood |
| --- | --- | --- | --- |
| Registration ASCII length | 10, 11, 12, 13, 14 | 38 | 62, 63, 64, 65, 66 |
| Registration UTF-8 bytes | 10, 11, 12, 13, 14 | 42 | 70, 71, 72, 73, 74 |
| Approval queue size, default | −1, 0, 1, 2, 3 | 50, 51 | 98, 99, 100, 101, 102 |
| Full branch ref length | 10, 11, 12, 13, 14 | 262 | 510, 511, 512, 513, 514 |
| Distinct refs | N/A, N/A, 0, 1, 2 | 50 | 98, 99, 100, 101, 102 |

The registration function uses 22 iterations with unique emails. The effective lower byte limit follows from the minimum character count. Near 72 bytes, keep 40 characters to isolate the byte limit. Valid input expects 201 and invalid input expects a 400 problem. The Manager queue uses the three ordered in-scope fixture versions, a Manager token and page zero. Set `--max-page-size` to the fixture's actual `S04_APPROVAL_QUEUE_MAX_PAGE_SIZE` if it differs from 100. Expect 200 within bounds and 400 outside.

For branch validation run `./mvnw -o -Dtest=TrackedBranchUpdateRequestBoundaryTest test` in the repository integration service with its Maven cache available. Negative array counts are impossible. Check nulls and malformed refs separately. This tests local constraints only. GitHub branch existence, stale changes versus no-op retries, actor scope and the approval state machine still need their own fixtures.

## Manual acceptance runners

**Do not run these against a shared or demo stack.** Some runners create identities, grants, documents, decisions, SQL fixtures or containers. Some contact GitHub. Review each entry point, its environment and cleanup behavior first. Use only authorized disposable resources, private credentials and a separate evidence directory. SQL fixtures cannot establish real grant authority. Live reads may require a runner that first creates test records.

Invoke a selected file directly from the repository root using `python3 -B tests/acceptance/<area>/<runner>.py` and its documented arguments. Keep sibling helper modules together. The following entries are opt-in and separate from automatic discovery.

| Area | Entry point | Original scenario |
| --- | --- | --- |
| documents | [approval_history_newman](../tests/acceptance/documents/approval_history_newman.py) | LIV-180 Postman |
| documents | [approval_read_integration](../tests/acceptance/documents/approval_read_integration.py) | API-122 / API-123 integration |
| documents | [approval_read_live](../tests/acceptance/documents/approval_read_live.py) | API-122 / API-123 live flow |
| documents | [authoring_review_newman](../tests/acceptance/documents/authoring_review_newman.py) | API-120 authoring Newman |
| documents | [review_comments_create](../tests/acceptance/documents/review_comments_create.py) | API-118 S01 integration |
| documents | [review_comments_read](../tests/acceptance/documents/review_comments_read.py) | API-117 S01 integration |
| documents | [review_context_integration](../tests/acceptance/documents/review_context_integration.py) | API-116 S01 integration |
| documents | [review_decision_acceptance](../tests/acceptance/documents/review_decision_acceptance.py) | API-120 acceptance |
| documents | [review_decision_integration](../tests/acceptance/documents/review_decision_integration.py) | API-120 S01 integration |
| documents | [review_decision_live](../tests/acceptance/documents/review_decision_live.py) | API-120 live flow |
| documents | [review_decision_newman](../tests/acceptance/documents/review_decision_newman.py) | API-120 live Newman |
| documents | [review_history](../tests/acceptance/documents/review_history.py) | API-121 S01 integration |
| documents | [review_minor_edit](../tests/acceptance/documents/review_minor_edit.py) | API-119 S01 integration |
| documents | [review_queue_integration](../tests/acceptance/documents/review_queue_integration.py) | API-115 S01 integration |
| documents | [review_queue_live](../tests/acceptance/documents/review_queue_live.py) | API-115 live flow |
| documents | [staff_review_live](../tests/acceptance/documents/staff_review_live.py) | staff review live integration |
| documents | [submit_guards](../tests/acceptance/documents/submit_guards.py) | API-113 live guards |
| documents | [submit_integration](../tests/acceptance/documents/submit_integration.py) | API-113 S01 integration |
| documents | [submit_newman](../tests/acceptance/documents/submit_newman.py) | API-113 live Newman |
| governance | [drift_resolution_smoke](../tests/acceptance/governance/drift_resolution_smoke.py) | LIV-132 governance E2E smoke |
| repository | [connect_newman](../tests/acceptance/repository/connect_newman.py) | LIV-152 Postman |
| repository | [github_live](../tests/acceptance/repository/github_live.py) | S02 live tests |
| repository | [list_newman](../tests/acceptance/repository/list_newman.py) | LIV-153 Postman |
| repository | [source_validation](../tests/acceptance/repository/source_validation.py) | LIV-122 |
| repository | [tracked_branches_newman](../tests/acceptance/repository/tracked_branches_newman.py) | LIV-160 / LIV-161 Postman |
