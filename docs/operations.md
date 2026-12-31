# Local operations

## Readiness before a demo


Run these read-only checks from the repository root on the existing Desktop
stack. The monitoring command expects both S05 workers and the S02 HTTPS
scrape profile. Investigate any mismatch before continuing.

```sh
docker context show
docker ps --filter label=com.docker.compose.project=livingdocs --format '{{.Names}} {{.Status}} {{.Ports}}'
docker system df
docker exec livingdocs-postgres-1 sh -c 'df -h /; grep MemAvailable /proc/meminfo'
docker exec livingdocs-ollama-1 ollama list
docker exec livingdocs-ollama-1 ollama ps
python3 -B scripts/verify_monitoring_runtime.py check --worker s05-index-worker --worker s05-execution-worker --require-s02-https
curl -fsS http://127.0.0.1:9090/api/v1/alertmanagers | python3 -c 'import json,sys; print(len(json.load(sys.stdin)["data"]["activeAlertmanagers"]))'
```

- If disk or memory falls below the packaging guards, defer the build.
  Inspect image and cache usage. Preserve volumes and previous release images.
- Check each TLS endpoint against its expected hostname and trusted CA.
  Record expiry without logging keys. Schedule renewal before expiry and
  retest the callback and workload trust chain after rotation.
- Confirm the approved Qwen and BGE model IDs before a run. On inference
  failure, check worker health, queue age and resource pressure. Preserve the
  job and event identifiers. Do not clear inbox records or replay a completed delivery.
- Zero active Alertmanagers means Prometheus cannot forward alerts through
  Alertmanager. Inspect the release discovery configuration and receiver
  profile before a delivery test. An operator must observe both firing and
  resolved at the intended receiver before relying on notifications.
- Record the reviewed SHA, image IDs, time window, observed failures and
  recovery decision. Keep tokens, headers and tenant data out of the record.

## Recovery boundaries

Use the [Compose runbook](../infrastructure/docker/README.md) to identify the project and storage first. Check service health and dependencies, then confirm queue progress, authenticated access and a scoped read. For Kafka, follow the [partition recovery procedure](../infrastructure/monitoring/README.md#s03-kafka-admission-recovery-f-03).

Use [isolated recovery checks](deployment.md#isolated-acceptance) before relying on a backup. Restore into a separate database with its own roles, validate migration history, compare fixture contents and verify runtime access. Stop on incompatible schemas or missing privileges. A prior frontend and Gateway image pair cannot undo database changes.

Review Docker log rotation, volume usage, model cache and archive retention before each build. Preserve rollback images, demo data and private evidence. Do not prune shared storage as part of startup.
