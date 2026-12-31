# Engineering evidence

## Accepted Core scenarios

[PR #122](https://github.com/huutienSE/LivingDocs/pull/122) integrated workspace grant delegation at `6e8b1cc6b09ec08a54492fe53814dc739925bad6`. Seven push workflows succeeded. The run conclusions alone do not verify individual scenarios.

[Backend](https://github.com/huutienSE/LivingDocs/actions/runs/52901450487) · [Auth chain](https://github.com/huutienSE/LivingDocs/actions/runs/52901450473) · [AI](https://github.com/huutienSE/LivingDocs/actions/runs/52901450565) · [Frontend](https://github.com/huutienSE/LivingDocs/actions/runs/52901450472) · [OpenAPI](https://github.com/huutienSE/LivingDocs/actions/runs/52901450495) · [Compose](https://github.com/huutienSE/LivingDocs/actions/runs/52901450494) · [Secrets](https://github.com/huutienSE/LivingDocs/actions/runs/52901450516)

| Scope | Owner decision and supporting observations |
| --- | --- |
| F-08 | Accepted. Browser save, scoped authorization audit and database readback confirmed tracked branch configuration. Automated regression covered stale revision recovery. |
| F-11 | Accepted on the reviewed implementation before merge. With no eligible Manager the reviewed version waited. After an independent Manager obtained verified access, approval and publication preserved the version ID and content hash without resubmission. |
| Golden Flow 1 | Accepted through the demonstrated authoring, source mapping, submission, Staff review, Manager approval and publication sequence. |
| Golden Flow 2 | Accepted through tracked push, grounded draft, human approval, publication and resolution of the corresponding drift. See the historical measurements below. |
| LD-D14 | Accepted for the Gateway on a single local node, with the limits below. |

[PR #121](https://github.com/huutienSE/LivingDocs/pull/121) integrated local packaging at `3684be5b`. These results precede the release freeze. Rebuild at the final SHA, verify seven ARM64 images, SBOMs, checksums, vulnerabilities and licenses, then check a fresh installation, full startup, smoke, recovery, TLS and alert delivery. Record the actual revision and enabled profiles. Keep private reports outside Git.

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
| Regression | Nine frontend repository tests and two Manager eligibility tests passed. Subsequent acceptance is recorded above. |

Repeat the [local checks](deployment.md) at the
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
