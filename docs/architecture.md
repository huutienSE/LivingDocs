# LivingDocs architecture

LivingDocs keeps source authority on the repository side and publication authority on the document side. A generated draft is an input to document governance. The publication path checks the source binding and the human decisions before creating an immutable Published version.

## System context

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

## Containers and ownership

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
        Prom[Prometheus and Grafana] -.->|Private metrics| S03
    end
```

| Component | Source of truth |
| --- | --- |
| S01 | Identity, platform and tenant membership, workspace roles, repository grants, and workload token policy. |
| S02 | GitHub installation and repository binding, tracked branches, source SHAs and webhook receipts. GitHub remains the authority for repository content. |
| S03 | Kafka admission, analysis jobs and attempts, structural findings, drift and reconciliation evidence. |
| S04 | Templates, documents, source links, version history, review and approval decisions, publication records and published events. |
| S05 | Derived document index, retrieval state, AI execution records and structured candidate results. |

Each service uses scoped access to its own PostgreSQL schema or database. Flyway owns schema changes. Runtime and migrator roles are separate. Service-to-service calls use scoped workload tokens and current authorization checks on sensitive paths. Gateway routing is an ingress control and the receiving service still checks the business resource and tenant scope.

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
    GitHub->>S02: PR preview or tracked-branch push
    S02->>Kafka: Publish authorized source event from outbox
    Kafka->>S03: Admit event and persist job before offset commit
    S03->>S03: Verify pinned snapshots, analyze Java and JS/JSX, check coverage
    alt PR preview
        opt Eligible evidence and AI execution enabled
            S03->>S05: Request a grounded preview
            S05-->>S03: Return findings and proposed edits when supported
        end
        S03->>S03: Record preview results without creating an official draft
    else Eligible tracked-branch change
        S03->>S05: Request scoped retrieval and inference
        S05->>S04: Read authorized published snapshot
        S05-->>S03: Return grounded evidence and suggested edit
        S03->>S04: Request Controlled Draft admission
        Humans->>S04: Review, approve and publish
        S04->>Kafka: Publish DocumentPublished from outbox
        Kafka->>S03: Reconcile eligible drift against published coverage
    end
```

Uncovered or stale items can remain open after publication. Resolution requires matching evidence and coverage. Duplicate messages reuse the existing job. If durable admission fails, the consumer retries the failed record rather than advancing the offset. Prometheus detects sustained retries by topic and partition.
