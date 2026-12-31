# DevOps and release engineering

LivingDocs builds services independently, checks integration on GitHub Actions and packages reviewed source for a self-hosted environment. Maintainers control installation and promotion. The packaging workflow has no deployment credentials for the target machine.

[CI checks](#continuous-integration) · [Packaging](#image-provenance) · [Deployment](deployment.md) · [Recovery](operations.md)

## Delivery pipeline

```mermaid
flowchart TD
    Branch[Topic branch] --> PR[Pull request to develop]
    PR --> Checks[Applicable CI checks]
    Checks --> Review[Review changes and reports]
    Review --> Merge[Authorized integration]
    Merge --> Verify[Check exact integration SHA]
    Verify --> Freeze[Freeze reviewed revision]
    Freeze --> Package[Build seven ARM64 images]
    Package --> Inspect[Verify manifest, archive and inventory]
    Inspect --> Test[Isolated acceptance]
    Test --> Decision{Release approved?}
    Decision -->|Yes| Install[Manual deployment and smoke checks]
    Decision -->|No| Hold[Hold promotion]
```

The diagram describes the release procedure. Only the CI and manual packaging portions are implemented as GitHub Actions workflows. Packaging success alone cannot promote a release.

## Git workflow

Start reviewable changes from `develop` on a scoped branch. Follow the [contribution guide](../CONTRIBUTING.md) for issue traceability and exceptions. Preserve the reviewed baseline, record the change scope and link verification results in the PR.

After integration, inspect the merged SHA and triggered runs. A PR head, a temporary merge ref and the final integration commit can differ. Compare their trees before transferring evidence. Promotion to `main`, tagging and publication require separate authorization.

## Continuous integration

| Workflow | Main responsibility | Evidence to inspect |
| --- | --- | --- |
| [Backend](../.github/workflows/backend-ci.yaml) | Java services and Gateway | Module results, integration fixtures and JUnit skips |
| [Authentication chain](../.github/workflows/auth-chain-ci.yaml) | Cross-service authorization checks | Newman request and assertion results |
| [AI service](../.github/workflows/ai-service-ci.yaml) | Python tests and isolated database checks | Discovery results and dedicated database execution |
| [Frontend](../.github/workflows/frontend-ci.yaml) | Browser client quality checks | Vitest results, type checking and build status |
| [OpenAPI](../.github/workflows/openapi-contract-ci.yaml) | Schema and Gateway alignment | Contract errors and internal route exposure checks |
| [Platform Compose](../.github/workflows/platform-compose-ci.yaml) | Infrastructure profiles and monitoring | Individual gate outcomes and explicit exclusions |
| [Secret scanning](../.github/workflows/secret-scanning-ci.yaml) | Tracked path and content checks | Flagged paths, with secret values kept private |

Trigger filters vary by workflow. A filtered run supplies no execution result. Record the event, SHA, run ID and attempt before comparing reports.

### Evidence retention

The [evidence utility](../scripts/ci_test_evidence.py) supports sanitized Java, frontend, Python, Newman and infrastructure reports. The corresponding upload steps specify 30-day retention. An expired archive can leave an accessible run summary without assertion-level evidence.

1. Match the report revision and workflow run to the candidate.
2. Inspect failed, skipped and excluded cases. Distinguish missing fixtures from passing assertions.
3. Avoid counting a database test twice when discovery and a dedicated phase overlap.
4. Preserve approved summaries privately before retention expires. Exclude raw request bodies, credentials and identifying data.

See [engineering evidence](evidence.md) for recorded runs and [testing](testing.md) for local checks.

## Image provenance

The [packaging script](../scripts/core_release.py) builds from Git archives of the selected commit. S03 and S04 also need event contracts in the build context. The normal build requires a clean checkout. A development draft may add reviewed frontend packaging inputs and carries a separate version suffix.

| Artifact | Contents |
| --- | --- |
| Frontend | Compiled React application served by non-root Nginx |
| API Gateway | Spring Cloud Gateway with configured routing |
| Four backend images | Identity, repository integration, source intelligence and document governance |
| AI image | FastAPI application and the index and execution worker entry points |

The AI API and workers reuse one application image. PostgreSQL, Redis, Kafka, Ollama, model weights and monitoring dependencies are separate installation inputs.

### Identity checks

A local image reference follows `livingdocs-local/<service>:v<version>-<revision-prefix>-<input-prefix>`. A tag can be reassigned. Check the full values before startup.

- `org.opencontainers.image.revision` identifies the Git commit.
- `org.opencontainers.image.version` identifies the package version.
- `io.livingdocs.input-sha256` identifies the packaged context.
- `manifest.json` records the expected service references and image IDs.
- `SHA256SUMS` covers the image archive and manifest. Compare against a trusted copy kept separately.

The script verifies Linux ARM64, expected images and labels. It rejects application overlays in the reviewed Compose configuration. Keep archives outside the repository. Generate and review per-image SBOMs, dependency advisories, licenses and redistribution terms separately. A checksum alone cannot establish artifact origin or vulnerability clearance.

## Manual package workflow

[Core release package check](../.github/workflows/core-release.yaml) uses manual dispatch with a full revision input. The job requires a matching GitHub SHA on `develop` or `main` and uses the `local-core-review` environment with read-only repository contents access.

The hosted ARM64 job checks tracked secrets, runs packaging tests, builds the default candidate, archives the images and checks SHA-256 values. It records checksums in the job summary. It does not publish registry images, transfer the package to the operator or start the local environment.

For the self-hosted procedure use [deployment](deployment.md). The default candidate version is `0.1.0-rc.1`. Building `0.1.0` requires reviewed committed inputs and explicit authorization. No Git tag is created by the build command.

## Runtime environments

| Environment | What it exercises | Boundary |
| --- | --- | --- |
| Development Compose | Local services, dependencies, workers and integrations | Uses private configuration and persistent volumes |
| Package smoke project | The reviewed frontend and Gateway with existing S01 | Tests only the stateless pair on loopback |
| Recovery fixture | Logical backup, restore, Flyway validation and service readiness | Isolated test data |
| Alert fixture | Synthetic firing and resolved notifications | Internal test receiver only |
| Kubernetes exercise | Gateway replicas, routing and recovery | Single Docker Desktop node |

### Kubernetes acceptance

The [Gateway exercise](../scripts/verify_core_kubernetes.py) uses Service DNS and two replicas with private connectivity to S01. Readiness controls endpoint availability. Liveness checks and per-instance counters provide additional evidence. The exercise observes request handling during a rolling restart and controlled Pod removal.

The measured requests tested input validation. They do not establish authenticated session continuity, a cross-version upgrade or resilience to physical host loss.

## Operational gates

Before promotion, verify the exact candidate using a fresh checkout, image identities, migration compatibility, private network boundaries, trusted TLS and the intended model digests. Check a complete startup independently of the two-container smoke project.

Prometheus rule evaluation and notification delivery are separate checks. Verify scrape targets and effective rule mounts, then observe firing and resolution at the intended receiver. Monitor Kafka lag together with job age and AI execution duration. See the [monitoring runbook](../infrastructure/monitoring/README.md).

### Rollback decision

If the new package fails, preserve evidence, the previous verified archive and current data. Check backend, migration and contract changes before selecting the prior image pair. The rollback helper refuses differences requiring compatibility review. Never restore a database merely to change a frontend image.

After a compatible rollback, repeat smoke checks and confirm existing published versions remain accessible. Document version rollback is a separate product capability outside Core.
