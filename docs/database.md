# Database Documentation — LivingDocs

## Database Strategy: Schema per Service

LivingDocs uses **PostgreSQL 17**. The four Spring services own separate schemas in `livingdocs`. The AI service owns `ai` in `livingdocs_ai`. Both databases share the PostgreSQL instance in the default Compose setup. Separate schema owners constrain writes, while storage and availability remain shared.

| Service | Database | Port (Local) | Notes |
|---|---|---|---|
| Identity & Organization | `livingdocs` | 5432 | `identity` · accounts, membership and access |
| Repository Integration | `livingdocs` | 5432 | `repository` · GitHub bindings and source authority |
| Source Intelligence | `livingdocs` | 5432 | `intelligence` · analysis and drift |
| Document Governance | `livingdocs` | 5432 | `document` · versioning and human decisions |
| AI | `livingdocs_ai` | 5432 | `ai` · pgvector, indexing and execution |

**ORM** — Java services use Spring Data JPA and Hibernate for entity persistence, with explicit SQL for operations such as queue claims. S05 uses Psycopg. Flyway owns schema changes.

**Migration coverage** — The 61 versioned migrations at `6e8b1cc6` define 82 application tables. The sections below list every table, with selected columns for 34 key tables. Migration files remain authoritative for defaults, nullability, indexes and constraints. Installed state must be checked separately.

**Access control** — Use service runtime roles for business operations and separate migrators for DDL. Set transaction-local scope on the same connection that performs the query. Check missing scope, cross-tenant requests and connection reuse under runtime privileges. Administrator access can mask policy failures.

**Recovery** — Preserve both databases, extension requirements and role definitions. Restore to an isolated target and compare Flyway checksums, ownership, scoped access, published hashes and outstanding jobs. Recheck index freshness against the published version. See [setup](local-setup.md), [recovery](deployment.md#isolated-acceptance) and [operating checks](operations.md).

---

## Schema per Service

### 1. Identity & Organization Service (`identity`)

An identity can join a tenant and then a workspace. A repository grant belongs to the recipient’s workspace membership. The requester and the person who verifies access have separate responsibilities.

[Flyway V1–V21](../backend/identity-organization-service/src/main/resources/db/migration/) · 29 tables

#### `identities` table
| Column | Type | Description |
|---|---|---|
| `identity_id` | `UUID` | Account primary key |
| `email` | `VARCHAR(320)` | Login address |
| `password_hash` | `TEXT` | Local credential hash when configured |
| `status` | `VARCHAR(32)` | Account lifecycle state |
| `authn_version` | `BIGINT` | Authentication revision |
| `admin_version` | `BIGINT` | Administrative concurrency check |

#### `tenants` table
| Column | Type | Description |
|---|---|---|
| `tenant_id` | `UUID` | Tenant primary key |
| `name` | `VARCHAR(255)` | Organization name |
| `status` | `VARCHAR(32)` | Tenant lifecycle state |
| `authz_revision` | `BIGINT` | Revision of tenant authorization data |

#### `tenant_memberships` table
| Column | Type | Description |
|---|---|---|
| `membership_id` | `UUID` | Membership primary key |
| `identity_id` | `UUID` | Account joining the tenant |
| `tenant_id` | `UUID` | Organization boundary |
| `status` | `VARCHAR(32)` | Membership state |
| `ended_at` | `TIMESTAMPTZ` | End of access |

#### `workspaces` table
| Column | Type | Description |
|---|---|---|
| `workspace_id` | `UUID` | Workspace primary key |
| `tenant_id` | `UUID` | Owning tenant |
| `name` | `VARCHAR(255)` | Workspace name |
| `row_version` | `BIGINT` | Concurrent update check |

#### `workspace_memberships` table
| Column | Type | Description |
|---|---|---|
| `workspace_membership_id` | `UUID` | Workspace membership primary key |
| `tenant_membership_id` | `UUID` | Parent tenant membership |
| `workspace_id` | `UUID` | Assigned workspace |
| `identity_id` | `UUID` | Member identity |
| `role_set_version` | `BIGINT` | Revision of assigned roles |

#### `repository_grants` table
| Column | Type | Description |
|---|---|---|
| `grant_id` | `UUID` | Grant primary key |
| `workspace_membership_id` | `UUID` | Recipient of access |
| `repository_connection_id` | `UUID` | S02 connection under review |
| `status` | `VARCHAR(16)` | Grant lifecycle state |
| `verification_status` | `VARCHAR(16)` | Independent verification outcome |
| `verified_binding_revision` | `BIGINT` | Repository binding checked during verification |
| `verified_at` | `TIMESTAMPTZ` | Verification time |

#### `refresh_sessions` table
| Column | Type | Description |
|---|---|---|
| `session_id` | `UUID` | Browser session identity |
| `identity_id` | `UUID` | Session owner |
| `current_token_hash` | `CHAR(64)` | Current refresh token digest |
| `csrf_hash` | `CHAR(64)` | CSRF verifier |
| `idle_expires_at` | `TIMESTAMPTZ` | Inactivity limit |
| `absolute_expires_at` | `TIMESTAMPTZ` | Hard expiry |
| `rotation_count` | `BIGINT` | Completed refresh rotations |

#### `authorization_audit` table
| Column | Type | Description |
|---|---|---|
| `audit_id` | `UUID` | Audit record |
| `actor_identity_id` | `UUID` | Actor responsible for the change |
| `action` | `VARCHAR(64)` | Operation performed |
| `target_table` | `VARCHAR(64)` | Affected resource type |
| `authz_revision` | `BIGINT` | Authority revision at the operation |

**Relationship** — A workspace membership must refer to the same tenant as its workspace. A pending grant confers no access. Verification binds the recipient to an authorized repository revision. Revocation or a changed binding can invalidate later access.

```mermaid
erDiagram
    TENANTS ||--o{ WORKSPACES : contains
    WORKSPACES ||--o{ WORKSPACE_MEMBERSHIPS : includes
    TENANT_MEMBERSHIPS ||--o{ WORKSPACE_MEMBERSHIPS : qualifies
```

#### `role_catalog` table
Defines role codes and their valid scopes.

#### `permission_catalog` table
Lists actions that can be granted through roles.

#### `role_permissions` table
Maps each role to its permission codes.

#### `tenant_role_assignments` table
Tracks role assignments for tenant memberships.

#### `workspace_role_assignments` table
Tracks role assignments for workspace memberships.

#### `provisioning_operations` table
Records operator requests and their fingerprints for replay detection.

#### `platform_role_assignments` table
Tracks platform privileges independently of tenant roles.

#### `operator_principals` table
Associates a named database operator with an application identity.

#### `platform_authority_state` table
Records one-time bootstrap use and the platform authorization revision.

#### `platform_authorization_audit` table
Records platform authority changes and their actors.

#### `authority_http_operations` table
Links a grant operation to its request digest and result.

#### `tenant_invitations` table
Tracks recipients and the lifecycle of invitations.

#### `authority_admin_operations` table
Records administrative request identities and resulting workspace references.

#### `refresh_token_history` table
Retains spent token hashes for reuse detection.

#### `tenant_provisioning_requests` table
Stores organization requests submitted for platform review.

#### `tenant_provisioning_request_audit` table
Records decisions and status changes for each request.

#### `tenant_provisioning_receipts` table
Stores the outcome and fingerprint used to reconcile provisioning retries.

#### `external_identities` table
Maps a provider issuer and subject to a local account.

#### `oauth_contexts` table
Binds a temporary OAuth flow to its state and browser context.

#### `user_profiles` table
Stores the display name separately from authentication data.

#### `user_notification_preferences` table
Stores delivery channel, frequency and event preferences.

---

### 2. Repository Integration Service (`repository`)

A GitHub installation provides access to repositories. Each workspace connection maintains its own tracking configuration, observed source revisions and webhook history.

[Flyway V1–V14](../backend/repository-integration-service/src/main/resources/db/migration/) · 16 tables

#### `github_connections` table
| Column | Type | Description |
|---|---|---|
| `github_connection_id` | `UUID` | Installation binding |
| `tenant_id` | `UUID` | Owning tenant |
| `external_installation_ref` | `VARCHAR(255)` | Provider installation reference |
| `credential_ref` | `VARCHAR(512)` | Reference to credential material |
| `status` | `VARCHAR(32)` | Connection state |

#### `repository_connections` table
| Column | Type | Description |
|---|---|---|
| `repository_connection_id` | `UUID` | Local repository binding |
| `workspace_id` | `UUID` | Owning workspace |
| `github_connection_id` | `UUID` | Parent GitHub connection |
| `external_repo_id` | `VARCHAR(100)` | Stable provider identifier |
| `repository_full_name` | `VARCHAR(300)` | Display name from GitHub |
| `default_branch` | `VARCHAR(255)` | Provider default branch |
| `binding_revision` | `BIGINT` | Version of the access binding |
| `config_revision` | `BIGINT` | Revision used when changing tracking |

#### `tracked_branches` table
| Column | Type | Description |
|---|---|---|
| `tracked_branch_id` | `UUID` | Local tracking record |
| `repository_connection_id` | `UUID` | Parent repository |
| `ref_name` | `VARCHAR(512)` | Full case-sensitive Git ref |
| `active` | `BOOLEAN` | Whether the ref participates in tracking |
| `configured_at` | `TIMESTAMPTZ` | Configuration time |

#### `webhook_deliveries` table
| Column | Type | Description |
|---|---|---|
| `delivery_id` | `UUID` | Local receipt |
| `github_connection_id` | `UUID` | Installation receiving the delivery |
| `provider_delivery_key` | `VARCHAR(255)` | Provider identity used to detect redelivery |
| `event_type` | `VARCHAR(128)` | GitHub event family |
| `classification` | `VARCHAR(64)` | Receipt classification |
| `received_at` | `TIMESTAMPTZ` | Arrival time |

#### `source_target_heads` table
| Column | Type | Description |
|---|---|---|
| `repository_connection_id` | `UUID` | Connection in scope |
| `target_kind` | `VARCHAR(16)` | Branch or pull request |
| `target_ref` | `VARCHAR(512)` | Target identifier |
| `head_sha` | `VARCHAR(40)` | Observed head commit |
| `base_sha` | `VARCHAR(40)` | Base revision when available |
| `merge_base_sha` | `VARCHAR(40)` | Common ancestor when available |
| `source_revision` | `BIGINT` | Source authority revision |
| `snapshot_fingerprint` | `VARCHAR(64)` | Snapshot identity for comparison |

#### `repository_event_outbox` table
| Column | Type | Description |
|---|---|---|
| `event_id` | `UUID` | Stable event identity across retries |
| `occurrence_id` | `UUID` | Logical source occurrence |
| `partition_key` | `VARCHAR(128)` | Kafka ordering key |
| `semantic_fingerprint` | `VARCHAR(64)` | Event content identity |
| `status` | `VARCHAR(16)` | Publication state |
| `attempt_count` | `INTEGER` | Dispatch attempts |
| `lease_expires_at` | `TIMESTAMPTZ` | Publisher lease deadline |
| `kafka_offset` | `BIGINT` | Offset after broker acknowledgement |

**Relationship** — One connection can track several branch refs. The provider default branch is only metadata. Writing a new set requires the expected configuration revision. An empty set intentionally disables tracking.

```mermaid
erDiagram
    REPOSITORY_CONNECTIONS ||--o{ TRACKED_BRANCHES : tracks
    REPOSITORY_CONNECTIONS ||--o{ SOURCE_REVISIONS : records
```

**Transactional outbox** — A retry preserves the event ID and immutable content. If Kafka accepts a message but the publisher cannot save the acknowledgement, S03 can identify the redelivery.

#### `trigger_policy_revisions` table
Versions the rules that govern repository triggers.

#### `source_revisions` table
Records observed commit SHAs by target ref.

#### `source_validation_receipts` table
Captures the head and configuration checked by a validation request.

#### `export_operations` table
Stores export operation state. Controlled Git export remains outside Core.

#### `export_provenance` table
Tracks export commit and pull request references where supplied.

#### `github_authorization_contexts` table
Scopes GitHub installation selection to the initiating user and workspace.

#### `repository_connection_audits` table
Captures repository administration actions and their actors.

#### `policy_authority_clock` table
Maintains the authority revision counter for policy changes.

#### `webhook_binding_directory` table
Maps provider installation and repository identifiers to scoped connections.

#### `webhook_occurrences` table
Separates a logical event occurrence from its transport delivery.

---

### 3. Source Intelligence Service (`intelligence`)

A Kafka receipt admits durable work. A job may produce several findings, and only findings with sufficient evidence can support a drift issue.

[Flyway V1–V5](../backend/source-intelligence-service/src/main/resources/db/migration/) · 10 tables

#### `analysis_jobs` table
| Column | Type | Description |
|---|---|---|
| `job_id` | `UUID` | Analysis identifier |
| `repository_connection_id` | `UUID` | S02 source binding |
| `target_ref` | `VARCHAR(512)` | Target under analysis |
| `comparison_before_sha` | `VARCHAR(128)` | Earlier side of the comparison |
| `authoritative_target_sha` | `VARCHAR(128)` | Pinned target commit |
| `current_attempt_id` | `VARCHAR(128)` | Active worker attempt |
| `lease_expires_at` | `TIMESTAMPTZ` | Claim expiry |
| `overall_outcome` | `VARCHAR(32)` | Business assessment |
| `coverage_summary` | `JSONB` | Coverage by analysis unit |
| `safe_diagnostics` | `JSONB` | Bounded operational diagnostics |

#### `analysis_findings` table
| Column | Type | Description |
|---|---|---|
| `finding_id` | `UUID` | Finding identity |
| `job_id` | `UUID` | Parent analysis |
| `drift_issue_id` | `UUID` | Optional association with a discrepancy |
| `unit_disposition` | `VARCHAR(32)` | Outcome for the analyzed unit |
| `impact_outcome` | `VARCHAR(32)` | Assessed effect |
| `evidence_payload` | `JSONB` | Structured source evidence |

#### `drift_issues` table
| Column | Type | Description |
|---|---|---|
| `drift_issue_id` | `UUID` | Issue primary key |
| `document_id` | `UUID` | Logical S04 document reference |
| `claim_id` | `VARCHAR(128)` | Affected documentation claim |
| `issue_identity_key` | `VARCHAR(64)` | Identity across repeated observations |
| `state` | `VARCHAR(32)` | Reconciliation state |
| `opened_at_sha` | `VARCHAR(128)` | Commit that opened the discrepancy |
| `last_observed_sha` | `VARCHAR(128)` | Most recently evaluated commit |
| `last_consistent_sha` | `VARCHAR(128)` | Latest observed agreement |

#### `drift_evidence` table
| Column | Type | Description |
|---|---|---|
| `drift_evidence_id` | `UUID` | Observation identity |
| `drift_issue_id` | `UUID` | Affected discrepancy |
| `finding_id` | `UUID` | Supporting finding |
| `observation_kind` | `VARCHAR(32)` | Evidence category |
| `evaluated_target_sha` | `VARCHAR(128)` | Evaluated source commit |
| `document_bound_sha` | `VARCHAR(128)` | Revision linked to the document |
| `resolution_event_id` | `UUID` | Publication event associated with resolution |

#### `repository_event_inbox` table
| Column | Type | Description |
|---|---|---|
| `event_id` | `UUID` | Received event identity |
| `job_id` | `UUID` | Admitted analysis job |
| `correlation_id` | `UUID` | Trace reference |
| `repository_connection_id` | `UUID` | Source binding |

#### `controlled_draft_work` table
| Column | Type | Description |
|---|---|---|
| `job_id` | `UUID` | Originating analysis |
| `execution_id` | `UUID` | S05 request identity |
| `operation_id` | `UUID` | S04 candidate operation |
| `deadline_at` | `TIMESTAMPTZ` | Absolute work deadline |
| `next_poll_at` | `TIMESTAMPTZ` | Next execution status check |
| `candidate_fingerprint` | `VARCHAR(64)` | Candidate request identity |
| `draft_version_id` | `UUID` | Accepted S04 draft when available |
| `reason` | `VARCHAR(100)` | Outcome explanation |

**Relationship** — An analysis finding can exist without a drift issue. A drift observation references both the issue and its supporting finding. A later publication must match the affected target and source coverage.

```mermaid
erDiagram
    ANALYSIS_JOBS ||--o{ ANALYSIS_FINDINGS : produces
    DRIFT_ISSUES |o--o{ ANALYSIS_FINDINGS : groups
    DRIFT_ISSUES ||--o{ DRIFT_EVIDENCE : accumulates
    ANALYSIS_FINDINGS ||--o{ DRIFT_EVIDENCE : supports
```

**Concurrency** — Queue claims use `FOR UPDATE SKIP LOCKED` and bounded leases. The current attempt controls completion. If database admission fails, the affected Kafka offset remains pending. A crash after the database commit is reconciled through the inbox.

#### `target_analysis_fences` table
Prevents older analysis work from superseding a newer target revision.

#### `repository_event_quarantine` table
Retains broker coordinates and a reason when source admission cannot proceed.

#### `document_event_inbox` table
Identifies processed publication events and the document revision in scope.

#### `document_event_quarantine` table
Records invalid publication events by broker position and payload digest.

---

### 4. Document Governance Service (`document`)

A document is a stable container. Each version passes through its own review workflow. Content revisions identify the exact text considered at each decision.

[Flyway V1–V19](../backend/document-governance-service/src/main/resources/db/migration/) · 23 tables

#### `document_templates` table
| Column | Type | Description |
|---|---|---|
| `template_id` | `UUID` | Template identity |
| `scope_type` | `VARCHAR(16)` | Scope category |
| `name` | `VARCHAR(255)` | Display name |
| `document_type` | `VARCHAR(100)` | Type of document the template supports |
| `status` | `VARCHAR(32)` | Template lifecycle |

#### `document_collections` table
| Column | Type | Description |
|---|---|---|
| `collection_id` | `UUID` | Collection identity |
| `workspace_id` | `UUID` | Owning workspace |
| `name` | `VARCHAR(255)` | Collection name |
| `default_template_version_id` | `UUID` | Optional template baseline |
| `archived_at` | `TIMESTAMPTZ` | Archive time |

#### `documents` table
| Column | Type | Description |
|---|---|---|
| `document_id` | `UUID` | Stable identity across versions |
| `collection_id` | `UUID` | Parent collection |
| `repository_connection_id` | `UUID` | Source repository binding |
| `title` | `VARCHAR(500)` | Display title |
| `status` | `VARCHAR(32)` | Document lifecycle |

#### `document_versions` table
| Column | Type | Description |
|---|---|---|
| `document_version_id` | `UUID` | Version identity |
| `document_id` | `UUID` | Parent document |
| `version_no` | `INTEGER` | Document-local version number |
| `state` | `VARCHAR(32)` | Publication lifecycle |
| `review_stage` | `VARCHAR(32)` | Current review step |
| `revision` | `BIGINT` | Optimistic concurrency value |
| `source_sha` | `VARCHAR(128)` | Pinned source revision |
| `origin` | `VARCHAR(32)` | How this version was created |
| `published_at` | `TIMESTAMPTZ` | Time of publication |

#### `content_revisions` table
| Column | Type | Description |
|---|---|---|
| `content_revision_id` | `UUID` | Exact revision identity |
| `document_version_id` | `UUID` | Parent version |
| `revision_no` | `INTEGER` | Edit sequence |
| `content_text` | `TEXT` | Stored document body |
| `content_format` | `VARCHAR(16)` | Representation of the body |
| `content_hash` | `VARCHAR(64)` | Digest used to compare reviewed content |
| `hash_algorithm` | `VARCHAR(40)` | Algorithm used for the digest |
| `predecessor_id` | `UUID` | Previous content revision |
| `provenance_verified` | `BOOLEAN` | Whether the origin was verified |

#### `source_links` table
| Column | Type | Description |
|---|---|---|
| `source_link_id` | `UUID` | Link identity |
| `document_version_id` | `UUID` | Bound version |
| `repository_connection_id` | `UUID` | Target repository |
| `source_path` | `VARCHAR(1024)` | File path relative to the source repository |
| `symbol` | `VARCHAR(255)` | Optional symbol selector |
| `section_ref` | `VARCHAR(255)` | Linked section in the document |

#### `review_decisions` table
| Column | Type | Description |
|---|---|---|
| `review_decision_id` | `UUID` | Staff decision identity |
| `document_version_id` | `UUID` | Reviewed version |
| `reviewer_identity_id` | `UUID` | Staff actor |
| `round_no` | `INTEGER` | Review round |
| `decision` | `VARCHAR(32)` | Recorded outcome |
| `expected_revision` | `BIGINT` | Version precondition |
| `resulting_stage` | `VARCHAR(32)` | Stage after the decision |

#### `approval_decisions` table
| Column | Type | Description |
|---|---|---|
| `approval_decision_id` | `UUID` | Final decision identity |
| `approver_identity_id` | `UUID` | Manager actor |
| `decision` | `VARCHAR(32)` | Recorded outcome |
| `approved_content_revision_id` | `UUID` | Exact revision approved |
| `approved_content_hash` | `VARCHAR(64)` | Digest of approved text |
| `idempotency_key` | `VARCHAR(128)` | Retry identity |

#### `document_candidate_receipts` table
| Column | Type | Description |
|---|---|---|
| `operation_id` | `UUID` | S03 candidate operation |
| `idempotency_key` | `VARCHAR(128)` | Request retry key |
| `repository_connection_id` | `UUID` | Repository boundary |
| `workspace_id` | `UUID` | Workspace boundary |

#### `outbox_events` table
| Column | Type | Description |
|---|---|---|
| `event_id` | `UUID` | Published event identity |
| `document_id` | `UUID` | Aggregate identity |
| `document_version_id` | `UUID` | Published version |
| `aggregate_revision` | `BIGINT` | Per-document publication order |
| `partition_key` | `VARCHAR(67)` | Kafka routing key |
| `payload` | `JSONB` | Event body |
| `status` | `VARCHAR(16)` | Dispatch state |
| `published_at` | `TIMESTAMPTZ` | Broker publication time |

**Relationship** — Version number, content revision and publication order serve different purposes. The version number identifies the candidate. The approved revision and hash bind a decision to exact text. The aggregate revision orders publications across versions of one document.

```mermaid
erDiagram
    DOCUMENT_COLLECTIONS ||--o{ DOCUMENTS : groups
    DOCUMENTS ||--o{ DOCUMENT_VERSIONS : contains
    DOCUMENT_VERSIONS ||--o{ CONTENT_REVISIONS : records
    DOCUMENT_VERSIONS ||--o{ SOURCE_LINKS : anchors
    DOCUMENT_VERSIONS ||--o{ REVIEW_DECISIONS : receives
    DOCUMENT_VERSIONS ||--o{ APPROVAL_DECISIONS : receives
```

**Approval continuity** — A version can remain at the approval stage while no eligible Manager is available. Compare the reviewed version ID and content hash with the approval snapshot and published readback before concluding that the same text was published.

#### `template_versions` table
Keeps numbered template structures and formatting rules.

#### `review_comments` table
Associates reviewer comments with a version and section.

#### `revalidation_records` table
Links a source check to the previous review stage and outcome.

#### `document_evidence_refs` table
Points to artifacts supporting a version.

#### `document_audits` table
Records document lifecycle actions in their workspace and repository scope.

#### `submit_requests` table
Retains submission preconditions and retry identity.

#### `document_creation_receipts` table
Reconciles duplicate creation requests to the original document.

#### `document_draft_receipts` table
Reconciles draft creation requests to the resulting version.

#### `publish_receipts` table
Retains publication request identity and outcome for safe retries.

#### `source_mapping_assessments` table
Records mapping completeness at the assessed version.

#### `publication_revisions` table
Orders publication events per tenant and document.

#### `template_audits` table
Records changes to governed templates.

#### `collection_audits` table
Records collection administration actions.

---

### 5. AI Service (`ai`)

Published documents remain authoritative in S04. S05 stores a derived search index and a separate record of each generation request.

[Flyway V1–V2](../ai-service/migrations/) · 4 tables

#### `document_indexes` table
| Column | Type | Description |
|---|---|---|
| `tenant_id` | `UUID` | Tenant boundary |
| `workspace_id` | `UUID` | Workspace boundary |
| `repository_id` | `UUID` | Repository scope |
| `document_id` | `UUID` | Source document |
| `desired_generation` | `BIGINT` | Requested indexing generation |
| `active_generation` | `BIGINT` | Generation available for retrieval |
| `version_id` | `UUID` | Published S04 version |
| `snapshot_fingerprint` | `TEXT` | Snapshot identity |
| `model_version` | `TEXT` | Embedding model identity |
| `chunking_version` | `TEXT` | Text segmentation policy |

#### `index_sync_jobs` table
| Column | Type | Description |
|---|---|---|
| `sync_id` | `UUID` | Synchronization identity |
| `idempotency_key` | `UUID` | Retry identity |
| `generation` | `BIGINT` | Generation assigned to the request |
| `snapshot` | `JSONB` | Snapshot metadata without full text |
| `status` | `TEXT` | Indexing state |
| `lease_until` | `TIMESTAMPTZ` | Worker claim expiry |
| `expires_at` | `TIMESTAMPTZ` | Job expiry |

#### `context_chunks` table
| Column | Type | Description |
|---|---|---|
| `chunk_id` | `UUID` | Chunk primary key |
| `document_id` | `UUID` | Parent index within scope |
| `generation` | `BIGINT` | Index generation |
| `ordinal` | `INTEGER` | Position in the generation |
| `section_path` | `JSONB` | Markdown section hierarchy |
| `chunk_text` | `TEXT` | Excerpt up to 2,048 bytes |
| `embedding` | `PUBLIC.VECTOR(1024)` | BGE-M3 vector used for cosine distance |

#### `executions` table
| Column | Type | Description |
|---|---|---|
| `execution_id` | `UUID` | Execution identity within scope |
| `job_id` | `UUID` | Originating S03 job |
| `s03_attempt_id` | `VARCHAR(128)` | Requesting analysis attempt |
| `task_kind` | `TEXT` | Assessment or document update |
| `request_fingerprint` | `CHAR(64)` | Immutable request identity |
| `deadline_at` | `TIMESTAMPTZ` | Caller deadline |
| `status` | `TEXT` | Execution lifecycle |
| `attempt_token` | `UUID` | Current worker ownership token |
| `lease_until` | `TIMESTAMPTZ` | Worker deadline |
| `result` | `JSONB` | Validated assessment for successful or inconclusive execution |

**Relationship** — `context_chunks` references the parent index through tenant, workspace, repository and document IDs. The generation and ordinal distinguish chunks within that scope.

```mermaid
erDiagram
    DOCUMENT_INDEXES ||--o{ CONTEXT_CHUNKS : contains
```

**Row-level security** — The [index policies](../ai-service/migrations/V1__create_scoped_context_index.sql) use `app.tenant_id`, `app.workspace_id` and `app.repository_id`. Missing values cannot satisfy the scope predicates. The index and execution workers have distinct database roles and claim functions.

**Vector retrieval** — The [retrieval query](../ai-service/app/context_repository.py) filters by scope, binding revision, current snapshots and model and policy versions. It orders candidates by cosine distance using `<=>` and breaks ties by chunk ID. A close match cannot confer access. Model changes require checking embedding compatibility and reindexing affected content.

**Execution identity** — A scoped idempotency key identifies retries. Another uniqueness constraint covers the job, S03 attempt and task kind within scope. A result is stored for `SUCCEEDED` or `INCONCLUSIVE`. A running execution needs an attempt token and an active lease. See [AI execution](ai.md#execution-lifecycle).

---

## Cross-Service Data Relationships (Logical)

```text
Identity & Organization (identity.identities)
    ├── Document Governance (review_decisions.reviewer_identity_id)
    └── Document Governance (approval_decisions.approver_identity_id)

Repository Integration (repository.repository_connections)
    ├── Identity & Organization (repository_grants.repository_connection_id)
    ├── Source Intelligence (analysis_jobs.repository_connection_id)
    └── Document Governance (source_links.repository_connection_id)

Source Intelligence (intelligence.analysis_jobs)
    └── AI (executions.job_id)

Document Governance (document.documents)
    ├── Source Intelligence (drift_issues.document_id)
    └── AI (document_indexes.document_id)

Document Governance (document.outbox_events)
    └── Source Intelligence (drift_evidence.resolution_event_id)
```

*These references cross ownership boundaries through [service APIs](api.md) and [events](../contracts/events/). The diagram does not imply cross-service foreign keys or cascading deletes.* A published version can be valid while an unrelated drift issue stays open.

---

## Redis Usage

| Service | Redis DB | Purpose |
|---|---|---|
| Identity & Organization | 0 (default) | [Login rate limiting](../backend/identity-organization-service/src/main/java/com/livingdocs/identity/security/RedisLoginRateLimiter.java) |
| Identity & Organization | 0 (default) | [Refresh token and session family limits](../backend/identity-organization-service/src/main/java/com/livingdocs/identity/security/RedisSessionRateLimiter.java) |
| Identity & Organization | 0 (default) | [OAuth rate limiting](../backend/identity-organization-service/src/main/java/com/livingdocs/identity/security/OAuthRateLimiter.java) |

The [Compose configuration](../infrastructure/docker/compose.yaml) disables Redis snapshots and append-only persistence. A restart can affect transient limits. PostgreSQL retains refresh session records, grants and publication history.
