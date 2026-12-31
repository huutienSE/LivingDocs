# Testing LivingDocs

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
