# LivingDocs architecture

LivingDocs tracks the relationship between a published document and the source code it describes. When code changes, the system must answer three questions. Which sections could be stale? What evidence supports an edit? Has an authorized person published a version that addresses the change?

[High-level design](#high-level-design-hld) · [Microservices](#microservice-boundaries) · [Gateway](#gateway-routing) · [Communication](#communication-patterns) · [Data flow](#data-flow) · [Scaling](#scalability-design) · [Operations](#observability-and-recovery)

## Architecture guides

| Question | Related design |
| --- | --- |
| Which service owns the data and where are tenant boundaries enforced? | [Database architecture](database.md) |
| Which routes can a browser or workload call? | [API reference](api.md) |
| How does a source fact become a proposed edit? | [Self-hosted AI](ai.md) |
| How does a reviewed commit become a deployable artifact? | [DevOps and release engineering](devops.md) |

## High-level design (HLD)

The design separates interactive document work from background analysis. A reviewer needs an immediate decision on permissions and version conflicts. An analysis job may need multiple source reads, indexing and a model run. Keeping those operations out of the webhook request lets the system acknowledge delivery and track completion independently.

| Design concern | Architectural decision | Consequence |
| --- | --- | --- |
| Source accuracy | Bind evidence to repository, target and immutable revisions | Recheck currentness before using a result that may have arrived late. |
| Publication authority | Only document governance can publish a version | AI output enters a review process. A preview cannot create an official draft. |
| Failure isolation | Persist outgoing events and incoming work at service boundaries | Recovery can redeliver events. Consumers must recognize duplicates. |
| Tenant isolation | Check permissions at the owning service and scope database access | A valid browser token alone cannot authorize a document or repository operation. |

### Product context

```mermaid
flowchart LR
    Developer[Developer]
    Reviewer[Staff reviewer]
    Manager[Eligible manager]
    GitHub[GitHub]
    LD[LivingDocs]
    Models[Ollama models]

    Developer -->|Connect, author and submit| LD
    Reviewer -->|Review and decide| LD
    Manager -->|Approve and publish| LD
    LD -->|Read repository source and authorize GitHub App access| GitHub
    GitHub -->|Webhook deliveries| LD
    LD -->|Scoped embedding and inference inputs| Models
```

### Service topology

```mermaid
flowchart TB
    subgraph Public["Public request boundary"]
        FE[React client] --> GW[API Gateway]
        GH[GitHub] -->|Supported webhook route| GW
    end
    subgraph Platform["Private service network"]
        GW --> S01[S01 Identity]
        GW --> S02[S02 Repository]
        GW --> S03[S03 Source Intelligence]
        GW --> S04[S04 Document Governance]
        S02 -->|Outbox| K[Kafka]
        K -->|Inbox| S03
        S03 -->|Pinned snapshots| S02
        S04 -->|Current authority| S01
        S04 -->|Source validation| S02
        S03 -->|Scoped context and execution| S05[S05 AI]
        S05 -->|Scoped document snapshot| S04
        S05 --> Ollama[Ollama]
        S04 -->|DocumentPublished outbox| K
        S02 -->|GitHub API| GH
        S01 --- Redis[(Redis)]
        S01 --- Pg[(PostgreSQL and pgvector)]
        S02 --- Pg
        S03 --- Pg
        S04 --- Pg
        S05 --- Pg
        Grafana --> Prometheus
        Prometheus -.->|Scrape| Targets[Gateway, services, workers and database exporter]
    end
```

The diagram shows logical dependencies. Shared PostgreSQL infrastructure hosts separate service schemas. Each arrow to PostgreSQL represents access to the caller's own data. The monitoring arrows represent a separate management network path.

## Microservice boundaries

| Service | Owns and persists | Collaborations |
| --- | --- | --- |
| [S01 Identity and Organization](../backend/identity-organization-service/) | Identities, memberships, roles, repository grants and workload policy in `identity` | Issues tokens and checks current authority. Uses Redis for supporting runtime state. |
| [S02 Repository Integration](../backend/repository-integration-service/) | Connections, tracked targets, configuration revisions, delivery receipts and outbox in `repository` | Verifies GitHub deliveries and supplies authorized source snapshots. GitHub owns the source content. |
| [S03 Source Intelligence](../backend/source-intelligence-service/) | Inbox, jobs, analysis attempts, evidence and drift in `intelligence` | Reads pinned source from S02, requests AI work from S05 and submits eligible drafts to S04. |
| [S04 Document Governance](../backend/document-governance-service/) | Templates, sections, source links, versions, decisions, audit and publication outbox in `document` | Checks actor and source authority, accepts controlled drafts and emits publication events. |
| [S05 AI](../ai-service/) | Derived index, retrieval state, executions and candidate results in `ai` in the AI database | Reads authorized published context from S04. Separate workers index content and execute model requests with Ollama. |

S01–S04 use Java and Spring Boot. S05 uses Python and FastAPI. Flyway owns schema changes. Runtime roles have separate privileges from migration roles. Tenant-scoped paths use transaction-local context and PostgreSQL row-level security where configured. A service that needs another service's decision requests it through a contract.

## Gateway routing

The React client calls Spring Cloud Gateway. The [route configuration](../infrastructure/api-gateway/src/main/resources/application.yaml) matches HTTP method and path against explicit predicates. Service URIs come from configuration. Compose uses private service DNS. The examples below show why a shared URL prefix cannot determine the owner.

| Method and path | Destination | Decision at the destination |
| --- | --- | --- |
| `GET /api/v1/users/me` | S01 | Resolve the authenticated identity. |
| `PUT /api/v1/repositories/{repositoryId}/tracked-branches` | S02 | Check repository authority and expected configuration revision. |
| `POST /integrations/github/webhooks` | S02 | Verify the provider signature, binding and delivery identity. |
| `GET /api/v1/repositories/{repositoryId}/analysis-jobs` | S03 | Scope the job list to the authorized repository. |
| `POST /api/v1/document-versions/{versionId}/submit` | S04 | Check author permissions and version state. |
| `POST /api/v1/document-versions/{versionId}/publish` | S04 | Recheck approval, eligibility and publication preconditions. |

The Gateway verifies S01-issued JWTs on protected browser routes. Signed webhook delivery has its own authentication mechanism. Workload calls use scoped service credentials. Internal AI execution endpoints and management listeners stay outside the public route table. The [API catalog](../contracts/openapi/README.md) distinguishes implemented operations from contract-only routes.

## Communication patterns

| Pattern | Example | Completion and failure semantics |
| --- | --- | --- |
| Synchronous HTTP | S04 checks authority with S01 and source binding with S02 | The caller needs a current decision. Unavailable authority cannot be treated as permission. |
| Optimistic concurrency | A client reads `configRevision` and sends `expectedConfigRevision` on update | On conflict, reload current state and reconcile the requested edit before retrying. |
| Event delivery | S02 and S04 write outbox records for Kafka. S03 records incoming work. | Delivery is at least once. Durable admission precedes offset acknowledgement. |
| Asynchronous HTTP execution | S03 submits work to [S05](../contracts/openapi/s05-ai.yaml) and reads status and result by execution ID | Admission returns an execution identity. Only a successful, validated result can support an edit. |

### Ordering and idempotency

The [source event](../contracts/events/repository-source-event.v1.schema.json) partition key covers tenant, workspace, repository connection, target kind and target ref. A PR and a tracked branch have different keys. Kafka orders records within a partition, but workers may finish out of order. S03 checks the authoritative revision and SHA before acting on late results.

A producer retry retains the event identity. A duplicate with matching content reuses existing work. Conflicting content for the same identity requires a durable disposition. If the consumer crashes after the database commit but before offset acknowledgement, redelivery finds the existing receipt. There is no distributed transaction across PostgreSQL and Kafka.

## Data flow

The system carries references and evidence across service boundaries. The source event identifies a change. S03 obtains the authorized source separately. S05 receives scoped context for generation, and S04 decides whether to admit the result.

```mermaid
flowchart TD
    Event[Source event] --> Verify{Current authorized snapshots?}
    Verify -->|No| Stop[Record outcome or retry transient failure]
    Verify -->|Yes| Parse[Extract Java and JS/JSX facts]
    Parse --> Match{Evidence supports a linked section?}
    Match -->|No| Gap[Retain incomplete or unmatched evidence]
    Match -->|Yes| Context[Retrieve scoped published context]
    Context --> Model[Generate and validate proposed edit]
    Model -->|Rejected or expired| Stop
    Model -->|Valid preview| Preview[Store preview only]
    Model -->|Eligible official change| Draft[S04 validates draft admission]
    Draft -->|Accepted| Review[Human review and approval]
    Review -->|Published| Reconcile{Publication covers the original drift?}
    Reconcile -->|Yes| Resolved[Resolve matching drift]
    Reconcile -->|No| Open[Keep drift open]
```

### Evidence and retrieval

1. **Extract.** JavaParser and Babel inspect pinned snapshots without executing repository code. S03 distinguishes production and test sources and records structural facts with SHA, path, symbol and line range.
2. **Match.** The [analysis orchestrator](../backend/source-intelligence-service/src/main/java/com/livingdocs/analysis/service/impl/DriftAnalysisOrchestratorServiceImpl.java) evaluates source coverage. File-level evidence cannot prove a method-level change. Successful parsing alone cannot establish behavioral coverage.
3. **Generate.** S05 uses BGE-M3 embeddings and pgvector to retrieve relevant context within the authorized scope. Qwen proposes an edit through Ollama. Grounding and output validation constrain what can return to the [draft worker](../backend/source-intelligence-service/src/main/java/com/livingdocs/analysis/service/impl/ControlledDraftWorker.java).
4. **Reconcile.** The [publication event](../contracts/events/document-published.v1.schema.json) identifies a document revision and source links. S03 checks scope, revision, source SHA and coverage. A valid publication with no source links cannot resolve a drift issue.

## Repository access and approval continuity

S01 checks the requester and recipient independently. A Technical Lead can request a repository grant for themselves or an eligible Developer, Staff member or Manager in the same workspace. The repository must be bound to that workspace. Pending grants confer no access. An independent authorized Owner verifies the request.

S04 checks current authority and separation of duties at decision time. A version that passed Staff review can wait for an eligible Manager. Adding one does not itself approve the version. The Manager must review the same content and explicitly approve before publication.

## Golden Flow 1 — governed document publication

```mermaid
sequenceDiagram
    actor Dev as Developer
    actor Staff
    actor Manager
    participant Gateway
    participant S01 as S01 Identity
    participant S02 as S02 Repository
    participant S04 as S04 Governance
    Dev->>Gateway: Create draft linked to source
    Gateway->>S04: Authenticated request
    S04->>S01: Verify current actor scope
    S04->>S02: Resolve the bound source revision
    Dev->>Gateway: Submit draft
    Gateway->>S04: Submit for Staff review
    Staff->>Gateway: Review and pass
    Gateway->>S04: Record Staff decision
    Manager->>Gateway: Final approve and publish
    Gateway->>S04: Enforce role eligibility and revision
    S04->>S01: Check current authorization
    S04->>S02: Revalidate source when required
    S04->>S04: Persist Published version, audit and outbox
```

## Golden Flow 2 — drift and assisted update

```mermaid
sequenceDiagram
    participant GitHub
    participant S02 as S02 Repository
    participant Kafka
    participant S03 as S03 Intelligence
    participant S05 as S05 AI
    participant S04 as S04 Governance
    actor Humans as Staff and Manager
    GitHub->>S02: Signed webhook via Gateway
    S02->>S02: Verify delivery and binding, persist receipt and eligible event
    S02->>Kafka: Publish authorized source event from outbox
    Kafka->>S03: Admit event and persist job before offset commit
    S03->>S02: Check current target and request pinned snapshots
    S02-->>S03: Authorized source revisions
    S03->>S03: Analyze Java and JS/JSX, check coverage
    alt PR preview
        opt Eligible evidence and AI execution enabled
            S03->>S05: Request a grounded preview
            S05-->>S03: Return findings and proposed edits when supported
        end
        S03->>S03: Record preview results without creating an official draft
    else Eligible tracked-branch change
        S03->>S05: Request scoped retrieval and inference
        S05->>S04: Read authorized published snapshot
        S05-->>S03: Execution identity and state
        S05->>S05: Worker runs bounded inference and validates output
        S03->>S05: Read execution status and result
        S05-->>S03: Grounded evidence and suggested edit on success
        S03->>S04: Request Controlled Draft admission
        S04->>S04: Validate source, version and candidate
        Humans->>S04: Review, approve and publish via Gateway
        S04->>Kafka: Publish DocumentPublished from outbox
        Kafka->>S03: Reconcile eligible drift against published coverage
    end
```

Uncovered or stale items can remain open after publication. Resolution requires matching evidence and coverage. Duplicate messages reuse the existing job. If durable admission fails, the consumer retries the failed record rather than advancing the offset. Prometheus detects sustained retries by topic and partition.

## Scalability design

The following mechanisms separate work across processes. Capacity depends on the workload and available resources. Only the Gateway has a documented two-replica acceptance exercise.

| Component | Existing mechanism | Constraint to measure before increasing concurrency |
| --- | --- | --- |
| Gateway | An internal Kubernetes Service distributes requests across ready Pods. | Measure authenticated request latency, downstream saturation and per-Pod errors during rollout. |
| Kafka consumers | Partition keys group events by target. Long analysis runs outside the consumer poll loop. | Active consumers in a group are bounded by partition count. One blocked partition can delay unrelated targets sharing it. |
| S03 workers | [Job claims](../backend/source-intelligence-service/src/main/resources/db/migration/V3__repository_event_inbox_and_worker_queue.sql) use row locking with `SKIP LOCKED` and leases. | Watch oldest queued work, lease expiry, database connections and GitHub request limits. Extra workers cannot remove upstream quotas. |
| S05 workers | Indexing and [execution](../ai-service/app/execution_worker.py) run separately. Execution is bounded by a lease and deadline. | Both workloads share model and memory capacity. Measure queue wait separately from inference latency before adding workers. |
| PostgreSQL | Separate schemas and roles isolate ownership on shared infrastructure. | Monitor connection pools, lock waits, disk growth and vector query latency. Shared storage remains a common failure domain. |

## Observability and recovery

Prometheus scrapes private metrics and Grafana displays service and infrastructure health. Trace a delivery through its event ID, Kafka partition and offset, analysis job, AI execution and document version where available. Keep identifiers in restricted diagnostic records and use bounded metric labels. Exclude raw source, prompts, credentials and document bodies.

| Symptom | First check | Recovery boundary |
| --- | --- | --- |
| Partition stops advancing | Inspect `S03KafkaAdmissionPartitionBlocked`, dependency health and the failed offset. | Restore the dependency and confirm retained records drain. Preserve the consumer offset and inbox. |
| Kafka lag is zero but no draft appears | Check job outcome, preview mode, evidence coverage, execution status and S04 admission. | A preview or insufficient evidence can legitimately produce no draft. Do not relax the guard. |
| Publication succeeds but drift stays open | Compare the publication revision, target SHA, section and source links with the original issue. | Resolve only the matching issue after verified reconciliation. |

See [monitoring](../infrastructure/monitoring/README.md), [operations](operations.md) and [acceptance evidence](evidence.md) for checks and measured limits.

## Deployment and trust boundaries

### Local Core acceptance topology

```mermaid
flowchart LR
  Browser -->|loopback 13000| Nginx --> Gateway
  Gateway -->|private host route| S01[Existing Compose S01]
  Probe[Local Kubernetes probe] --> DNS[Gateway ClusterIP]
  DNS --> A[Gateway Pod A]
  DNS --> B[Gateway Pod B]
  A --> S01
  B --> S01
  Prometheus[Isolated Prometheus] --> Alertmanager --> Receiver[Internal status receiver]
```

Run the Compose and Kubernetes checks separately. The Kubernetes exercise targets
S01 only, uses an internal Service and disables service account token mounting.
Its Secret reference supplies issuer and audience settings. Signing keys stay with
S01. Pod recovery on one host cannot establish physical host availability.
The database recovery check uses a separate, network-isolated PostgreSQL fixture.

### Local release boundaries

| Boundary | Risk | Required check before access |
| --- | --- | --- |
| Browser and GitHub | A broad tunnel exposes private APIs or management paths | Keep the browser local. Limit any webhook tunnel to the approved POST path. Verify TLS, callback origin, signature rejection and delivery deduplication separately. |
| Host and containers | A published data port can expose tenant data | Bind host ports to loopback. Keep PostgreSQL, Redis, Kafka, model inference and management endpoints off the public ingress. Review the effective port list after each deployment. |
| Operator and workload | A leaked environment file or privileged DB login defeats separation | Keep keys outside the checkout and image layers. Use runtime roles for requests. Reserve migration credentials for the migration process. Test replacement credentials before revoking the old ones. |
| Package and runtime | A mutable tag or local mount changes the reviewed build | Compare the archive to an independently retained checksum, then match revision, platform, input hash and running image IDs. Refuse application overlays. |
| Host failure | One laptop holds the database and local image cache | Verify recovery with an isolated restore and retain a protected copy on a separate, approved device before claiming recovery from host loss. |
