# LIV-199 · Phase B evidence · 12/12/2026 ICT

**Status — Compose runtime PARTIAL at 9/10 targets. Real read traffic and monitoring outage PASS. S03 rollout, S01 host mapping, Staff Review and S04 outage remain gated by the ongoing LIV-130 work or reviewer fixture.**

## Candidate and scope

- Branch: feature/LIV-199-monitoring-acceptance. Worktree is attached.
- Base and HEAD: c36e94f6d42a5e56e7fdef4b1a80dc06fb3695c3, verified against GitHub develop after merge of PR #103 (LIV-205). The changes below are uncommitted.
- LIV-130 continues in the original worktree. During preparation the existing project was observed read-only. The runtime acceptance section below records the subsequently approved monitoring changes.

### Paths changed

| Area | Paths |
| --- | --- |
| S03 | backend/source-intelligence-service/src/main/java/com/livingdocs/analysis/config/ManagementEndpointGuardFilter.java, backend/source-intelligence-service/src/main/java/com/livingdocs/analysis/security/S03SecurityConfiguration.java, backend/source-intelligence-service/src/test/java/com/livingdocs/analysis/security/S03ManagementEndpointIntegrationTest.java |
| Compose and Prometheus | infrastructure/docker/compose.yaml, infrastructure/docker/.env.example, infrastructure/monitoring/prometheus/prometheus.yml, infrastructure/monitoring/prometheus/jobs/s02.yml, infrastructure/monitoring/prometheus/alerts.yml, infrastructure/monitoring/prometheus/alerts.test.yml |
| Grafana | infrastructure/monitoring/grafana/dashboards/ai-runtime.json, api-gateway.json, business-flow.json, database.json and system-health.json in that same directory |
| Verification and runbook | .github/workflows/platform-compose-ci.yaml, scripts/validate_monitoring_dashboards.py, scripts/verify_monitoring_runtime.py, tests/postman/liv199-monitoring.postman_collection.json, infrastructure/monitoring/README.md |
| Evidence | docs/implementation/LIV-199-monitoring-acceptance.md |

The approved 17 paths were used. The Gateway and System Health dashboard files were additionally needed to expire stale samples and show a monitoring gap on the most visible panels. This sanitized evidence file is the third addition requested for LIV-199.

### Runtime and authorization path

S02 TLS uses the existing management listener and a private scrape config with trusted public CA/certificate and SAN verification. The base Compose listener can be validated independently. Prometheus job and runtime directories mount separately from the base config. S05 worker discovery follows the declared opt-in files. S01 retains container management port 9092 and changes the host loopback default to 19192, preserving Kafka 9092/19092. PostgreSQL exporter reads a private password file using a dedicated monitoring login.

For S03, the servlet security chain permits exact GET /actuator/prometheus when the request reaches the separate management port. The existing Actuator guard enforces the port boundary, then the Prometheus registry exposes runtime metrics. The business filter chain still enforces its JWT/scope rules. No domain transaction, API contract or persistence code is part of this patch.

## Phase B preparation and isolated verification

| Test | Outcome |
| --- | --- |
| Worktree diff, dashboard JSON and workflow YAML syntax | PASS. Five dashboard files, 52 panels. The index is empty. |
| Effective Compose config with platform, services, gateway, observability, AI, operator and S05 profiles | PASS, no host port collisions. |
| Prometheus v3.5.0 full config with mounted rule/job/runtime paths | PASS for base and isolated TLS variant. Workers disabled in the fixture emitted expected missing-target-file warnings and yielded no active worker targets. |
| promtool rule tests | PASS. Seven rules loaded. Three scenario groups cover ServiceDown hold/recovery, reachable exporter with DB unavailable, and 503/504 alerting while excluding 401/403. |
| S03 Java 21 HTTP regression | PASS 5 tests total, 0 failures/errors/skips across S03ManagementEndpointIntegrationTest and S03ReadControllersIntegrationTest on disposable PostgreSQL. |
| Gateway Java 21 verify | PASS 58 tests, 0 failures/errors/skips. Includes public metrics denial, route/status histogram and downstream failures. |
| ReviewFlowMetricsTest Java 21 | PASS 4 tests, 0 failures/errors/skips. Includes rollback. |
| Temporary Docker PostgreSQL/exporter/Prometheus/Grafana | PASS. Exporter UP with 610 samples, Prometheus UP with 874. pg_up=1. PostgreSQL size and deadlocks series exist for both livingdocs and livingdocs_ai. Grafana datasource health and five provisioned dashboard UIDs passed. All dashboard PromQL was accepted by Prometheus. |
| Fixture TLS controls | PASS. Trusted certificate and matching hostname produced an actual scrape sample. Wrong CA and mismatched hostname failed with x509 errors. |
| Newman 6.2.2 collection and raw-counter reconciliation on an isolated HTTP fixture | PASS. 406 GETs over four scenarios. Normal folder ran 200 S01 reads and 200 S04 reads. Negative produced two 401s, downstream produced S01 200/S04 503, monitoring fixture produced one 200 per route. The response fixture and test counters verify the harness. |
| Read-only shared baseline and script smoke | PARTIAL. Runner read Gateway samples and the S04 alert state from the existing Prometheus. S04 UP and ServiceDown inactive at that sample. Existing DB has livingdocs_ai and lacks ld_monitor. |
| GitHub Actions for this candidate | NOT RUN. The workflow and fixture logic were validated locally. |

### Pre-apply runtime snapshot

Observation at **18:27 ICT** (Phase B pre-apply). Prometheus, Gateway, S01, S04, S05 API, index worker and execution worker were UP. S02 HTTP scrape was rejected with 400 (TLS listener), S03 scrape returned 401, and postgres-exporter had no Docker name/target connection. This was **7/10 UP**. The Phase A snapshot at 18:02 showed the same DOWN targets. The runtime update below records the later result.

| Shared gate | State |
| --- | --- |
| Candidate config applied, HTTPS S02 scrape and all ten targets active/UP | BLOCKED pending coordinated runtime window |
| Live Newman 200 iterations and exact Prometheus/Grafana route/status evidence | NOT RUN |
| Real Staff review through Gateway, canonical DB/audit and metric delta/replay | NOT RUN |
| Controlled S04 stop, 503 vs S01 2xx, alert firing/recovery | NOT RUN |
| Controlled Prometheus stop, business PASS and Grafana gap | NOT RUN |
| Authenticated shared Grafana views and sanitized screenshots | NOT RUN |

## Pre-apply coordination plan

1. Confirm LIV-130 has reached a safe checkpoint. Determine the trusted certificate source for the current S02 overlay and prepare a private scrape override and worker files. Use the existing S02 listener.
2. Provision the missing ld_monitor login and pg_monitor grant using separately approved DB authority and a private password file. Start only postgres-exporter. There is no planned migration or PostgreSQL restart.
3. Recreate Prometheus and Grafana with LIV-199 mounts and existing TSDB/Grafana volumes. Both monitoring endpoints can be briefly unavailable during the apply. Rebuild/recreate only S03 with its verified overlays and a compatible image that preserves any already-running LIV-130 capability. S03 may briefly pause API traffic, Kafka consumption and worker execution. Verify readiness, unchanged persisted offsets/jobs, and the new management endpoint before starting acceptance. A healthy S01 with its effective non-conflicting mapping can remain active.
4. Run real traffic and one approved review fixture. Exercise S04 and Prometheus outages in distinct approved windows. Capture/restore the exact service and use the runbook recovery steps even if any assertion fails. The S04 test pauses S04 requests while retaining other services. The Prometheus test produces at least 60 seconds of deliberate scrape interruption. Replay/mutations, screens and audit evidence use approved scope and private credentials.

See the [monitoring runbook](../../infrastructure/monitoring/README.md).

## Runtime acceptance on the existing livingdocs project

Date 12/12/2026, all times ICT. Candidate branch and base/HEAD are the same as above. This update adds evidence to this file. The shared test used the live Gateway and existing S01-issued access token and a readable existing document fixture. No reviewer action was applied to the existing document.

### Application and identities

- Preflight at 18:46 found eight completed S03 jobs, an installed LIV-130 controlled-draft schema and no queued/running S05 executions. The index and execution workers were running. LIV-130 continued changing live S03/S04 images during the window. Owner confirmed that the S04 outage window was unsafe.
- The S02 certificate was exported as public material from its configured deployment keystore and matched the served fingerprint. SHA-256 prefix 26c8d7daf6348ef8. HTTPS port 9093 returned metrics with the configured CA and server name repository-integration-service. A hostname outside the SAN was rejected. S02 did not need to be recreated for its scrape to work.
- Created ld_monitor with pg_monitor and CONNECT to livingdocs. The role check confirmed membership, CONNECT, and absence of superuser, role-creation, DB-creation, replication and BYPASSRLS privileges. The exporter reads its password through a private mount. PostgreSQL and Kafka were left running.
- Recreated Prometheus and Grafana with the verified effective project, existing volumes livingdocs_prometheus_data and livingdocs_grafana_data, and the new mount layout. Prometheus image SHA prefix 63805ebb8d2b39201, Grafana 74144189b38447fac, exporter 38606faa38c547875. Their container prefixes after apply were 71cc74b7a897, 9925d5f121e3 and f47869c6733b. Full promtool config passed both on the resolved mount layout before apply and inside the actual running container afterward.
- Live S01 image prefix 394543c6702b62c59 stayed in service. Its management endpoint is scraped internally. Applying host port 19192 requires recreating S01, which was deferred while the same stack served LIV-130 tests. Kafka listeners were preserved.
- S03 image prefix changed from b979af3de901c6fa1 at preflight to e21ba78a69c1e1b73 at the post-apply snapshot as part of concurrent work. The live S03 runtime was preserved by LIV-199. Management port 9094 still returns 401, and the Gateway and S03 business port both denied /actuator/prometheus with 401. LIV-199's S03 fix passed HTTP regression in the isolated checkout and awaits integration into the compatible LIV-130 runtime image.

### Prometheus before and after

| Target | 18:46 before | 18:53 after apply | Samples scraped after apply |
| --- | --- | --- | ---: |
| Prometheus | UP | UP | 823 |
| Gateway | UP | UP | 942 |
| S01 | UP | UP | 694 |
| S02 | DOWN, HTTP 400 | UP over HTTPS | 299 |
| S03 | DOWN, HTTP 401 | DOWN, HTTP 401 | 0 |
| S04 | UP | UP | 612 |
| S05 API | UP | UP | 244 |
| S05 index worker | UP | UP | 38 |
| S05 execution worker | UP | UP | 35 |
| postgres-exporter | DOWN, DNS | UP | 2,844 |

PostgreSQL returned pg_up=1 and both pg_database_size_bytes and pg_stat_database_deadlocks for livingdocs and livingdocs_ai. At 19:01:50 after outage recovery, the only active ServiceDown alert was S03 firing. S02 and postgres-exporter were UP and their old alerts were no longer active.

### Real traffic, failures, and recovery

| Gate | Result | Evidence |
| --- | --- | --- |
| Gate 2 monitoring runtime | PARTIAL, 9/10 UP | S02 and PostgreSQL recovered; S03 and S01 host mapping deferred as described above. Five Grafana dashboards opened in an authenticated browser session and issued successful datasource queries. All 52 dashboard panels validated against live Prometheus. |
| Gate 3 read-only Newman | PASS on retry | 18:56:01–18:57:49. 200 iterations, 400 HTTP 200, 1,000 assertions, 0 failures. Prometheus snapshots at 18:55:49 and 18:58:04. Raw Gateway counter deltas were +200 on s01-get-api-038-038/200 and +200 on s04-get-api-099-110/200. The process start sample stayed the same. |
| First normal attempt | FAIL, retained | 18:53:41–18:54:25. 153 HTTP 200 and one HTTP 500 on API-101, then Newman bailed. The Gateway metric recorded s04-get-api-099-110/500. This test did not establish a cause. |
| Negative auth traffic | PARTIAL | Gateway correctly rejected the unauthenticated S01 GET with 401. The Newman Problem Details assertion failed because this response had an empty body and no Content-Type. Four additional read-only requests without credentials all returned 401. The raw pre-route Gateway 401 counter increased by four across scrapes 19:01:19–19:01:49 with unchanged Gateway process start. |
| Committed Staff Review/replay | BLOCKED, NOT RUN | The available actor has DOCUMENT_AUTHOR and DOCUMENT_READ. This checkpoint needs a real Staff actor with DOCUMENT_STAFF_REVIEW and a separate LIV-199 review fixture. Fixture creation and the Staff decision remain pending. The component rollback test remains PASS. |
| Gate 4, S04 outage | BLOCKED, NOT RUN | Owner confirmed that S04 remains needed for ongoing LIV-130 tests. S04 was not stopped in this run. |
| Gate 5, monitoring outage | PASS | Only Prometheus stopped at 18:58:36. Startup requested at 18:59:41 and readiness restored at 18:59:42, retaining the same container and volume. All 40 Newman reads (20 S01, 20 S04) ran within the 65-second outage and returned HTTP 200. Prometheus range query: last UP point before stop 18:58:21, first recovered point 18:59:51, 15s step. Grafana shows the gap and resumes the traces without joining them. |
| Final regression | PASS | Gateway Maven verify 58 tests, and the S03 read/management subset 5 tests, all with zero failures/errors/skips. Live mounted Prometheus config and Git diff --check passed. |

Raw counter source for the normal run was PromQL:
~~~promql
sum by (routeId, httpStatusCode) (
  spring_cloud_gateway_requests_seconds_count{
    job="api-gateway",
    routeId=~"s01-get-api-038-038|s04-get-api-099-110"
  }
)
~~~

Auth rejects before route selection were verified with:
~~~promql
sum by (status) (
  http_server_requests_seconds_count{job="api-gateway",status=~"401|403"}
)
~~~

### Grafana captures

The attached LIV-199-live-grafana evidence directory contains system-health.png, api-gateway.png, database.png, business-flow.png, ai-runtime.png, gateway-monitoring-outage.png, and gateway-401.png. The outage image uses the Gateway request rate by route panel and the exact time window around the stop/start. Captures were taken after authentication and use only operational panels and bounded labels. Raw Newman exports and authentication material remain private.

### Owner review

Remaining Compose checks are S03 runtime scrape, the S01 host mapping rollout, one authorized Staff Review fixture with audit and replay proof, and the S04 controlled outage. The 401 Problem Details inconsistency is recorded for the Gateway runtime used by the test. This work does not establish external notification delivery. Parent LIV-135 still requires Kafka lag/retry and persisted job correlation, AI provider/business outcome, Candidate Draft, DocumentPublished/reconciliation and Kubernetes per-Pod monitoring. No staging, commits, push, merge or Jira updates were performed.
