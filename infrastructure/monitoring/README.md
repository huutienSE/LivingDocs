# LivingDocs monitoring on Docker Compose · LIV-199

Prometheus scrapes every 15 seconds. Grafana provisions the Prometheus datasource and five dashboards from this checkout.

| Endpoint | Address |
| --- | --- |
| Prometheus, Grafana | Host loopback 9090 and 3001 |
| Gateway, S01–S04 metrics | Internal management ports 9091–9095 at /actuator/prometheus |
| S01 management on host | Loopback 19192 by default, controlled by S01_MANAGEMENT_HOST_PORT |
| S05 API / index / execution metrics | Docker ports 8000 / 8001 / 8002 at /metrics |
| PostgreSQL exporter | Docker postgres-exporter:9187/metrics |
| Kafka | Existing loopback 9092 and Docker kafka:19092 |

## Prepare the existing project

Record the project, actual overlays and image IDs, and verify the effective config and mounts for each affected service. Compose resolves relative paths against the first file. Use absolute private mount paths, keep the existing volume identities and pass the approved private env file. Use filtered reads or config validation, since raw Compose output can contain credentials.

- PostgreSQL exporter uses a dedicated login such as ld_monitor with pg_monitor and CONNECT as needed. Verify it has no admin, application, migrator, ownership or BYPASSRLS privileges. Provisioning this login requires explicit approval on the shared DB and is independent of business migrations.
- Set POSTGRES_EXPORTER_USER and POSTGRES_EXPORTER_PASSWORD_FILE. Use an absolute password-only file in a private directory, readable by the exporter container's UID/GID 65534. Set Grafana's private admin password as required. An existing Grafana data volume keeps its current account database.
- Set PROMETHEUS_RUNTIME_DIR to the private directory for the public CA and opt-in target files. Create s05-index-targets.json and s05-execution-targets.json there when their corresponding worker is expected. Example file contents follow.

~~~json
[{"targets":["s05-index-worker:8001"],"labels":{"service":"s05"}}]
~~~

~~~json
[{"targets":["s05-execution-worker:8002"],"labels":{"service":"s05"}}]
~~~

Keep the file mounted when a configured worker is down. Disabled workers have no configured target. Full LIV-199 acceptance requires both workers and ten expected targets.

### S02 with the existing TLS overlay

Base Compose uses an HTTP listener. The current S02 TLS overlay uses HTTPS. Obtain the approved public CA or authorized self-signed certificate from deployment trust material and confirm its fingerprint. Place the PEM in tls/s02-ca.pem under PROMETHEUS_RUNTIME_DIR. Set PROMETHEUS_JOB_DIR to a private directory containing this s02.yml.

~~~yaml
scrape_configs:
  - job_name: repository-integration-service
    scheme: https
    metrics_path: /actuator/prometheus
    tls_config:
      ca_file: /etc/livingdocs-prometheus-runtime/tls/s02-ca.pem
      server_name: repository-integration-service
    static_configs:
      - targets: ["repository-integration-service:9093"]
        labels:
          service: s02
~~~

Verify hostname and certificate before apply. If 9093 is published on local loopback:

~~~zsh
curl --fail --silent --show-error \
  --cacert "$PROMETHEUS_RUNTIME_DIR/tls/s02-ca.pem" \
  --resolve repository-integration-service:9093:127.0.0.1 \
  https://repository-integration-service:9093/actuator/prometheus \
  --output /dev/null
~~~

Verify TLS rejects an unrelated CA and a hostname absent from the SAN. The scraper uses only public trust material.

### Validate and apply

From the LIV-199 checkout, set the zsh array LD_COMPOSE to the exact command for the existing project: docker compose -p livingdocs plus the approved absolute --env-file and ordered -f arguments. Use the candidate config for monitoring, preserve the active runtime overlays per service and compare the resolved mounts before applying.

~~~zsh
"${LD_COMPOSE[@]}" --profile services --profile gateway --profile platform --profile observability \
  config --format json | python3 scripts/verify_monitoring_runtime.py compose-ports
"${LD_COMPOSE[@]}" --profile observability run --rm --no-deps --entrypoint promtool prometheus \
  check config /etc/prometheus/prometheus.yml
"${LD_COMPOSE[@]}" --profile observability run --rm --no-deps --entrypoint promtool prometheus \
  test rules /etc/prometheus/alerts.test.yml
python3 scripts/validate_monitoring_dashboards.py
~~~

Agree the window with the Owner before recreating containers. Record previous S03 and monitoring image IDs and mount locations. If S03 is running LIV-130 code, use a compatible integration build containing the S03 management fix. Apply only affected services with up -d --no-deps. A healthy S01 with a non-conflicting effective host mapping can stay live. S02 stays on its verified TLS listener. Restore an affected service to its original image and Compose settings if readiness or security checks fail.

~~~zsh
python3 scripts/verify_monitoring_runtime.py check --require-s02-https \
  --worker s05-index-worker --worker s05-execution-worker \
  --grafana-url http://127.0.0.1:3001
python3 scripts/validate_monitoring_dashboards.py --prometheus-url http://127.0.0.1:9090
~~~

Set LIV199_GRAFANA_TOKEN privately or provide LIV199_GRAFANA_USER and LIV199_GRAFANA_PASSWORD. Verify Gateway and the S03 business port deny /actuator/prometheus. The S03 management port returns metric text and scoped business APIs still require JWT. Check database size and deadlock samples for both livingdocs and livingdocs_ai. Compare exporter up with pg_up to distinguish a scrape failure from a database connectivity failure.

## Acceptance procedures

Create a private Postman environment containing gatewayUrl, accessToken and documentId. Use the real S01 token for an actor authorized to read the existing document. Ensure token validity covers the scenario and refresh between scenarios. If using HTTPS, supply the approved CA via NODE_EXTRA_CA_CERTS. Keep raw reports private.

### Normal and negative requests

~~~zsh
umask 077
LIV199_EVIDENCE=$(mktemp -d)
COLLECTION=tests/postman/liv199-monitoring.postman_collection.json
python3 scripts/verify_monitoring_runtime.py snapshot > "$LIV199_EVIDENCE/normal-before.json"
newman run "$COLLECTION" -e "$LIV199_PRIVATE_POSTMAN_ENV" --folder normal -n 200 \
  --bail --reporters cli,json --reporter-json-export "$LIV199_EVIDENCE/normal-private.json"
sleep 20
python3 scripts/verify_monitoring_runtime.py snapshot > "$LIV199_EVIDENCE/normal-after.json"
python3 scripts/verify_monitoring_runtime.py reconcile \
  "$LIV199_EVIDENCE/normal-before.json" "$LIV199_EVIDENCE/normal-after.json" \
  "$LIV199_EVIDENCE/normal-private.json"
~~~

Expect 200 serial iterations with two GETs per iteration. Check Grafana API Gateway in the same window. The runner compares raw route/status counter deltas to Newman, verifies the scrape timestamps bracket the run and rejects a Gateway restart or counter regression. Reserve a quiet window if background traffic touches these routes. Prometheus range functions can extrapolate, so the runner uses raw snapshots for the exact count.

Run --folder negative -n 1 with separate snapshots and reconcile --scenario negative. These requests omit credentials and are rejected at the Gateway before a downstream route timer applies. Compare Gateway server 401 and its alert classification.

### Committed business metric

With a real API-created business fixture and allowed scope, use Developer submit and API-116 review context to obtain a Staff Review and current ETag. Submit one API-120 decision with an authorized Staff actor through Gateway. Compare HTTP response, state, API-121 history, canonical audit/DB readback and the delta of livingdocs_review_decisions_total for that decision. Replay the same idempotency key and verify no second transition or increment. Record component rollback and business negative evidence with their actual scope.

### Controlled outages

Execute only after Owner confirms a safe window and no Draft/governance activity is in progress. In the scenario shell register a cleanup trap for EXIT/INT/TERM that starts the affected service and verifies its readiness. Retain the verified start command in a separate terminal for process crashes.

- **S04** — Snapshot Gateway counters. Stop only S04. Run the downstream Newman folder once and verify S04 503 UPSTREAM_UNAVAILABLE and S01 200. After a fresh scrape, snapshot and reconcile --scenario downstream. Poll verify_monitoring_runtime.py check-s04 firing after its one-minute hold time plus scrape/evaluation delay. Restore S04 with start document-governance-service. Check readiness, check-s04 inactive and a successful API-101 with the same actor. A controlled Gateway timeout test separately covers 504.
- **Prometheus** — Capture the Gateway counter snapshot, stop only Prometheus and record the Unix epoch once it has stopped. Run the monitoring Newman folder once while it is stopped. Keep the outage at least 60 seconds. Record the end epoch before start prometheus and allow 45 seconds for recovery samples. Run verify_monitoring_runtime.py check-gap START_EPOCH END_EPOCH, check all scrape targets again and capture the Grafana gap over the same period. A 30-second freshness horizon tolerates two scrape intervals and exposes prolonged loss of data.

Keep sanitized timing, counts, status, PromQL and reviewed screenshots in docs/implementation. Keep raw reports, credentials, documents and identifying labels private. Rule firing on Prometheus is distinct from external notification delivery. Full LIV-135 requires the remaining platform and business gates.

### S03 Kafka admission recovery (F-03)

| Condition | S03 behavior |
| --- | --- |
| Permanently invalid record or authoritative conflict | Write the quarantine receipt in PostgreSQL, then acknowledge. A quarantine write failure uses the infrastructure retry path. |
| Duplicate event or equivalent logical occurrence | Reuse the existing job. Persist any new receipt before acknowledging. |
| Infrastructure failure during admission or publish reconciliation | Retry the failed record in place with the existing two-second backoff. The broker offset stays at or behind that record. |
| Business processing failure after admission | Follow the analysis worker lease, retry and terminal-outcome policy. The inbox record has already been committed. |

`S03KafkaAdmissionPartitionBlocked` fires on persistent retries over two minutes. Its topic and partition labels identify where work is accumulating. Check S03 readiness, dependency availability, consumer-group committed offsets and lag, then use the S03 logs to identify the affected offset and correlation. Restore the failed dependency and check the original offset advances, retained records drain and the corresponding inbox or quarantine receipts are present. The alert clears once retries leave the query window. Escalate to the S03 operator and Owner if dependency recovery stalls or broker retention risks expiring the pending record. Preserve the consumer group and offset. Any forced replay, offset change or quarantine override needs separate approval.

The Prometheus rule and recovery tests cover local rule evaluation and retry behavior. Alert routing and notification delivery are part of the deployment acceptance.
