# HTTP API contracts

| Owner | Specifications |
| --- | --- |
| S01 | [Identity, tenants and authorization](s01-identity.yaml) |
| S02 | [Repository connections and source authority](s02-repository.yaml) |
| S03 | [Analysis and drift](s03-intelligence.yaml) |
| S04 | [Documents and templates](s04-document.yaml) and [review](s04-document-review.yaml) |
| S05 | [AI service](s05-ai.yaml) |

The [route inventory](sprint3-route-inventory.json) is machine input for validation. Read the operation state, request and response schema, security requirements and actual service handler together. A candidate schema or allowlisted route alone cannot establish a usable capability.

## Core boundaries

- API-057/058 read and replace `trackedBranches`. Submit the current `configRevision` as `expectedConfigRevision`. Reload on conflict before applying an intentional change.
- API-139 expects `documentType` and structured sections. Use document authoring for free-form Markdown.
- API-109 contract modes for version changes and governance listing lack corresponding handlers. API-110 remains a contract. The client can compare version content it already retrieved.
- Controlled Git export, knowledge search, manual resync and recheck, trigger or replay controls and drift policy editing remain outside Core.

## Validation

From the repository root with PyYAML installed, run `python3 scripts/validate_gateway_openapi.py` and `python3 scripts/validate_liv151_authorization.py`. Review the [Gateway configuration](../../infrastructure/api-gateway/src/main/resources/application.yaml), service DTOs and frontend clients together. Keep internal operations off public routes. Verify actual success and failure responses in [integration tests](../../docs/testing.md).
