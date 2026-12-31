# S03 Source Intelligence

S03 records analysis jobs and drift in the `intelligence` schema. S02 owns repository access and pinned snapshots. S03 checks scope, currentness and lease ownership before committing results.

## Processing

- Commit the inbox record and durable job before acknowledging Kafka. Reuse an existing job on a duplicate. Quarantine permanently invalid input durably. Keep the partition blocked on infrastructure failure until admission can complete.
- Verify pinned base and head snapshots. Analyze supported Java with JavaParser and JavaScript/JSX with the pinned Node and Babel parser in the image. The parser reads source as data. Never execute submitted code.
- Distinguish production and test sources. A parse result alone cannot establish a behavioral change. Correlate supported structural facts with revision, path, symbol and line range. Preserve incomplete results when evidence is insufficient.
- A PR preview may request a grounded suggestion from S05. It cannot create an official draft. An eligible tracked push additionally requires the configured official mode, verified scope, relevant source coverage and S04 admission.
- Reconcile publication against the original drift and the published section. File-level evidence alone cannot prove a method-level match. Preserve unresolved items when coverage or currentness fails.

## Verification and recovery

Run `./mvnw -B -ntp clean verify`. Check skips for optional parser or pinned fixtures. Verify the [packaged parser](../../docs/local-setup.md#s03-parser) and follow [Kafka admission recovery](../../infrastructure/monitoring/README.md#s03-kafka-admission-recovery-f-03). Never clear inbox entries to reproduce a preview. See [Golden Flow 2](../../docs/architecture.md) for the cross-service sequence.
