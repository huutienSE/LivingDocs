# LIV-125 · S03 Kafka Inbox and Analysis Worker

## Local prerequisites

Use the existing `livingdocs` project and the Compose overlays recorded on the running containers. Preserve PostgreSQL and Kafka volumes. Back up PostgreSQL before applying S03 V3. Verify S02 V12, S03 V3, and the C1 topic before enabling the consumer.

- S03 consumer and worker are independently opt-in using `LIVINGDOCS_S03_CONSUMER_ENABLED` and `LIVINGDOCS_S03_WORKER_ENABLED`. Run both for Gate B.
- Use the existing Kafka bootstrap service `kafka:19092`, topic `livingdocs.repository.events.v1` and group `livingdocs.s03.repository-events.v1`. The topic is owned by S02. Keep local plaintext confined to the development stack. Production needs authenticated encrypted broker connections and topic ACLs.
- Mount `s03.secret` read-only from the existing external secret directory. Its S01 registry entry needs the intended tenant scope, `authorization:evaluate`, `source:resolve`, `source:validate`, `source:content`, and `document-mapping:lookup` on their approved audiences. Use the configured service origins and TLS trust. The worker fails startup if its workload secret is unreadable.
- Mount the GitHub App webhook secret in S02 at `/run/secrets/github/webhook-secret`. Configure the App to use the same value and a public HTTPS endpoint forwarding raw body and signature headers to `POST /integrations/github/webhooks`. The LIV-151 demo receiver discards the body.
- Use the explicitly authorized GitHub test repository and a tracked base/branch. Obtain approval before creating a commit, push or PR in the test repository.

## Runtime checks

Run these from the existing stack after applying the migration.

```sh
curl -fsS http://127.0.0.1:9094/actuator/health
docker port livingdocs-kafka-ui-1 8080
docker exec livingdocs-kafka-1 /opt/kafka/bin/kafka-topics.sh \
  --bootstrap-server kafka:19092 --describe --topic livingdocs.repository.events.v1
docker exec livingdocs-kafka-1 /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server kafka:19092 --describe --group livingdocs.s03.repository-events.v1 --members --verbose
```

S03 V3 provides two narrow DB functions. The worker claim returns only the claimed tenant, job and attempt. The quarantine function accepts approved codes, record coordinates, payload hash and optional correlation. Inbox replay uses a global unique event ID and a tenant-scoped read. A conflict in another tenant yields a generic rejection. Anything beyond a worker claim is read or written with transaction-local tenant context.

Consumer admission commits the Inbox and job together. A later Kafka offset failure causes redelivery. The original receipt and job stay durable. Source validation runs outside S03 transactions. At result persistence S03 checks the current attempt and C2 proof under its local locks and fences the target by revision. A source change after the final C2 check can be detected by the next valid event or revalidation. No distributed transaction covers that interval.

## Gate B

Start the existing read-only `kafka-ui` service using the observability profile. Its Compose default URL is `http://127.0.0.1:8091`. Confirm the actual mapping with `docker port livingdocs-kafka-ui-1 8080`. The cluster is `livingdocs-local`.

1. Enable S02 webhook admission/outbox and the Gateway webhook route after configuring the webhook secret. Enable the S03 consumer and worker.
2. Send an authorized real PR open/synchronize against a tracked base and a separate real push to a tracked branch. Use a Java change that produces structural evidence.
3. Record delivery ID, S02 receipt/outbox event ID, C1 key and headers, partition/offset, S03 Inbox job ID and worker attempt. Compare the exact head SHA and job status via API-078/079. Query API-081; use API-082/083/085 for a relevant drift issue.
4. Verify Kafka current/end offsets and lag in Kafbat. Lag zero establishes offset progress. Read the job and evidence to establish execution progress.

The worker uses C1 provider/binding/policy/generation expectations with API-070 before and after actual analysis. PR before-side provenance refers to the validated merge base. The original PR base tip stays in the admitted job facts. Initial assessment verifies the current source and records `INCONCLUSIVE` with `INITIAL_SNAPSHOT_BASELINE_UNAVAILABLE` until a one-sided snapshot is available. AI execution is outside this slice.

## Quarantine and recovery

Use the authorized DB operator account when inspecting `intelligence.repository_event_quarantine`. Runtime readers have no direct SELECT grant on quarantine. Correlate by topic, partition, offset, SHA-256 payload hash, safe code and correlation ID. Fix the source of malformed input or wiring before reenabling delivery. Keep recovery targeted to the affected delivery or record and preserve the original identity. A legitimate source event can be redelivered through GitHub when eligible. Do not reset the production group to repair a single job.

The listener holds the partition at a failed record while PostgreSQL is unavailable. A committed Inbox reuses the existing job on Kafka redelivery. Worker retry is independent: an expired claim can be replaced by a new attempt on the same job and exhausted work becomes terminal. Review the job's safe diagnostics and runtime logs. A replay HTTP endpoint is outside this slice.
