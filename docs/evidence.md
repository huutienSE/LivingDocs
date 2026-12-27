# Engineering evidence

## Core remediation integration

[PR #118](https://github.com/huutienSE/LivingDocs/pull/118) merged into `develop` at [967e960e](https://github.com/huutienSE/LivingDocs/commit/967e960efaff34bddbf154e644eb9412a5811d2a). The merged tree uses the S05 execution prompt v4. Prompt v5 qualification has separate local evidence.

| Check on the merged SHA | Result |
| --- | --- |
| Backend | 1,488 passed and 2 skipped. Both skipped cases require opted-in live GitHub fixtures. [Backend CI](https://github.com/huutienSE/LivingDocs/actions/runs/50753679110) |
| Frontend | 249 passed. [Frontend CI](https://github.com/huutienSE/LivingDocs/actions/runs/50753679106) |
| AI service | 18 passed in discovery and 4 PostgreSQL cases passed in the dedicated phase. [S05 CI](https://github.com/huutienSE/LivingDocs/actions/runs/50753679118) |
| HTTP security and administrative operations | 201 Newman requests and 340 assertions completed without failures. [Auth Chain CI](https://github.com/huutienSE/LivingDocs/actions/runs/50753679132) |
| Platform | Eight infrastructure gates passed. Three gates are marked NOT RUN for model provisioning, real inference and business runtime regression. [Platform Compose CI](https://github.com/huutienSE/LivingDocs/actions/runs/50753679114) |
| Contracts and tracked secrets | Both workflow checks passed. [OpenAPI CI](https://github.com/huutienSE/LivingDocs/actions/runs/50753679084) · [Tracked Secrets CI](https://github.com/huutienSE/LivingDocs/actions/runs/50753679127) |

Five evidence types were downloaded and the JSON reports matched the merged SHA. The artifacts have a retention window. Use their original run page if an artifact has expired.

## Fresh-clone verification

The same commit was cloned from GitHub and built in an isolated Compose project. Gateway and S01–S05 reached readiness, and the application roles were verified without superuser or BYPASSRLS privileges. Flyway reached S01 V21, S02 V14, S03 V5, S04 V19 and S05 V2. PostgreSQL reported pgvector 0.8.7. The browser client passed 249 tests, typecheck, and the production build. S05 passed all 22 fresh-clone tests with a PostgreSQL fixture.

A local browser signed in through the Gateway, then created a template as a Technical Lead and preserved form data on a duplicate-name rejection. A query in the isolated database verified version 1, its section description, and one create audit entry. Template list readback was denied for the actor without document-read access. The joined HTTP test uses separate authorized fixtures for list/detail and tracked-branch conflict readback.

BGE-M3 produced a 1,024-dimensional embedding. Qwen 2.5 Coder completed a synthetic route-mismatch fixture using the candidate's prompt v4 and returned INCONCLUSIVE after approximately 145 seconds. This is one CPU measurement. GitHub-triggered end-to-end latency and reconciliation remain acceptance gates.

## Earlier component evidence

- S02 GitHub App and source authority, including reauthorization and tracked-branch integration. [Repository integration evidence](implementation/S02/LIV-151-Flow1-E2E-evidence.json) · [PR #116](https://github.com/huutienSE/LivingDocs/pull/116)
- S03 durable Kafka admission and historical Gate B execution. [Kafka inbox and worker](implementation/LIV-125-kafka-inbox-worker.md) · [PR #98](https://github.com/huutienSE/LivingDocs/pull/98)
- S04 template CRUD and governed publication. [Template PR #109](https://github.com/huutienSE/LivingDocs/pull/109) · [Publication reconciliation PR #112](https://github.com/huutienSE/LivingDocs/pull/112)
- Historical integration release and operations evidence. [PR #114](https://github.com/huutienSE/LivingDocs/pull/114) · [Monitoring acceptance](implementation/LIV-199-monitoring-acceptance.md)

Historical runs establish the stated capabilities on their respective commits and fixtures. Keep the final continuous Golden Flow run, inference timing, and deployment or restore verification tied to the commit and environment that produced them.
