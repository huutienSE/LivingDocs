# Engineering evidence

## Local Core packaging

The draft used application source at `a3c2d710c6dd2e0c7ac48199cb43aa7eb7b70b8d`
and uncommitted frontend packaging. The local archive contained seven
Linux ARM64 images. Its SHA-256 was
`db99ed0f8eadd1c771248190508681465a7f2b26907ab940c52c74f93590777a`.
Keep the archive and its manifest outside Git.

| Check | Observed scope |
| --- | --- |
| Compose | Frontend and Gateway image IDs matched. Health, SPA, unauthenticated response and blocked management/webhook paths passed. A previous Gateway image and the restored candidate passed the same checks. |
| Recovery | PostgreSQL fixture restored. Flyway validated 21/14/5/19/2 migrations across S01–S05. Each service passed health checks in sequence. |
| Monitoring | A synthetic alert reached a local receiver in both firing and resolved states. Live operator notification remains unverified. |
| Local checks | The running Compose stack had 10 healthy scrape targets including S02 over HTTPS, eight healthy rules and zero active Alertmanagers. Five mounted dashboard files matched the checkout. The authenticated Grafana API check remains open. |
| Distribution | Seven CycloneDX inventories matched their local checksums. These inventories do not establish vulnerability or license clearance. The manual workflow passed actionlint 1.7.9. Hosted execution remains unverified. |
| LD-D14 | Docker Desktop kind v1.36.1, one ARM64 node. Two real Gateway Pods routed requests through Service DNS to Compose S01. Both reported readiness, liveness and route counter increments. A rolling restart took 28.26 s to restore two updated ready endpoints. Controlled removal of one Pod took 14.50 s to restore two endpoints. |
| Regression | Nine frontend repository tests and two Manager eligibility tests passed. Browser save and same-draft approval continuity still need separate evidence. |

Repeat the [local checks](local-setup.md#local-core-package-check) at the
final integrated SHA. A manual packaging workflow does not establish automated
deployment. Full fresh installation still requires separate evidence.

The Kubernetes probe sent an empty JSON object to the login route. All 11
rolling restart samples and 7 Pod removal samples returned the expected HTTP
400. The three distribution checks recorded per-Pod counter deltas of 1/1,
1/1 and 3/1. These samples demonstrate routing and validation during recovery.
They do not establish successful authentication, uninterrupted availability,
a version upgrade or physical host failover.

## Core candidate after PR #119

[Develop at 863dd696](https://github.com/huutienSE/LivingDocs/commit/863dd6962d76a5ed7dff4d2b7b6b7375bba976a0) has the same Git tree as the reviewed feature head `f3835a12`. All seven push workflows succeeded on attempt 1. Nine JSON report archives across five categories matched the candidate SHA and their run IDs.

| Candidate evidence | Result and scope |
| --- | --- |
| [Backend](https://github.com/huutienSE/LivingDocs/actions/runs/52132902622) | Five JUnit reports, 1,520 passed and 6 skipped. Two S02 cases require live GitHub opt-in. Four S03 cases require a real parser or pinned comparison fixture. |
| [Frontend](https://github.com/huutienSE/LivingDocs/actions/runs/52132902653) | 249 Vitest cases passed. |
| [AI service](https://github.com/huutienSE/LivingDocs/actions/runs/52132902657) | Discovery passed 24 and skipped 4 PostgreSQL cases. Those same four passed in the dedicated database phase. |
| [Authentication chain](https://github.com/huutienSE/LivingDocs/actions/runs/52132902567) | 201 Newman requests, 340 assertions, zero failures. |
| [Compose](https://github.com/huutienSE/LivingDocs/actions/runs/52132902539) | Eight gates passed. Model provisioning, live inference and business regression were outside this CI profile. |
| [OpenAPI](https://github.com/huutienSE/LivingDocs/actions/runs/52132902606) and [tracked secrets](https://github.com/huutienSE/LivingDocs/actions/runs/52132902520) | Both checks passed. |

The fresh checkout built six service images and passed frontend tests, typecheck and build, 11 Node parser tests, 21 focused S03 tests and 6 S04 tests. The S03 run included the four parser cases skipped by CI. The replay used the original PR base and head with the behavioral chain assertion enabled. Local reruns overlap the CI suites.

The build initially exhausted Docker VM storage. After reclaiming unused build cache and restarting the existing Kafka broker, the two S03 consumer groups reported zero lag across four partitions. Migration history, runtime roles and readiness were checked on the existing Compose installation. No empty database was provisioned for this checkout.

The owner accepted a live Golden Flow 2 demonstration before merge. A tracked-branch change produced a grounded draft. Staff review, Manager approval and publication led to reconciliation of the same drift. That run measured 130.006 seconds for inference, 279.777 seconds from push to draft receipt and 4.353 seconds from publication to resolution. These are single-run observations. The post-merge replay verified the parser and selected workflow components without duplicating the original webhook or creating another draft.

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
