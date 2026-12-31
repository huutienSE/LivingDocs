# API Documentation — LivingDocs

Browser clients use the **API Gateway at `http://127.0.0.1:8080`** in development. The ports in the service headings identify downstream processes.

> **Authentication** — Send `Authorization: Bearer <access-token>` on protected browser requests. Session operations use cookies and CSRF protection. GitHub signs webhook deliveries. Internal operations require workload authority.
>
> **Reading the tables** — Paths are shown in full. The Auth column describes the caller or required check. The owning service makes the final decision. Rows marked **Reserved** identify Gateway predicates without a supported Core operation. Never use these as integration targets.

---

## Gateway Route Prefixes

| Gateway Prefix | Downstream Service |
|---|---|
| `/api/v1/auth`, `/api/v1/users`, `/api/v1/tenants`, `/api/v1/platform` | Identity & Organization |
| `/api/v1/integrations/github`, `/integrations/github/webhooks` | Repository Integration |
| `/api/v1/workspaces/{workspaceId}/repository-connections` | Repository Integration |
| `/api/v1/repositories/{repositoryId}` | Repository Integration for source and tracking, Source Intelligence for analysis and drift |
| `/api/v1/analysis-jobs`, `/api/v1/drift-issues` | Source Intelligence |
| `/api/v1/documents`, `/api/v1/document-versions`, `/api/v1/review-queue`, `/api/v1/approval-queue` | Document Governance |
| `/api/v1/workspaces/{workspaceId}` | Document Governance for documents, templates and collections |

The [Gateway](../infrastructure/api-gateway/src/main/resources/application.yaml) matches exact method and path combinations. Prefixes are navigation aids. The tables cover 132 configured method/path pairs, including 31 reserved routes, plus 17 private operations. All `/internal/v1` paths below are service-to-service calls outside the public Gateway.

---

## Identity & Organization Service (`:8081`)

[S01 OpenAPI](../contracts/openapi/s01-identity.yaml) · [Controllers](../backend/identity-organization-service/src/main/java/com/livingdocs/identity/controller/)

### Authentication — `/api/v1/auth`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `POST` | `/api/v1/auth/register` | Public | Register an identity without creating a tenant |
| `POST` | `/api/v1/auth/login` | Public | Exchange local credentials for an access token and browser session |
| `POST` | `/api/v1/auth/refresh` | Session + CSRF | Rotate the refresh session and issue a new access token |
| `POST` | `/api/v1/auth/logout` | Session + CSRF | End the browser session |
| `GET` | `/api/v1/auth/google/start` | OAuth enabled | Start Google sign-in |
| `GET` | `/api/v1/auth/google/callback` | OAuth callback | Process the Google authorization response |
| `GET` | `/api/v1/auth/github/start` | OAuth enabled | Start GitHub sign-in |
| `GET` | `/api/v1/auth/github/callback` | OAuth callback | Process the GitHub authorization response |
| `POST` | `/api/v1/auth/oauth/complete` | OAuth context | Complete the browser sign-in flow |

**Login Request**
```json
{
  "email": "developer@example.com",
  "password": "<local-test-password>"
}
```

**Login Response**
```json
{
  "code": "LOGIN_SUCCEEDED",
  "message": "Login completed",
  "data": {
    "accessToken": "<redacted>",
    "tokenType": "Bearer",
    "expiresIn": 900
  }
}
```

The provider start routes share a parameterized controller. [Spring Security](../backend/identity-organization-service/src/main/java/com/livingdocs/identity/security/OAuthSecurityConfiguration.java) handles the callbacks.

The example omits response cookies. Preserve the session origin and send `X-CSRF-Token` where required. Do not log token values or cookies.

### Profile & Notifications — `/api/v1/users/me`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/users/me` | Bearer | Read the current profile |
| `PATCH` | `/api/v1/users/me` | Bearer | Update profile fields |
| `GET` | `/api/v1/users/me/access-context` | Bearer | Read active access context |
| `GET` | `/api/v1/users/me/notification-preferences` | Bearer | Read notification settings |
| `PATCH` | `/api/v1/users/me/notification-preferences` | Bearer | Change notification settings |
| `GET` | `/api/v1/users/me/tenant-invitations` | Bearer | List the caller's tenant invitations |
| `POST` | `/api/v1/users/me/tenant-invitations/{invitationId}/accept` | Invitee | Accept an invitation addressed to the caller |

### Tenant Invitations & Memberships — `/api/v1/tenants`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/tenants/{tenantId}/invitations` | Tenant authority | List tenant invitations |
| `POST` | `/api/v1/tenants/{tenantId}/invitations` | Tenant authority | Invite a user |
| `POST` | `/api/v1/tenants/{tenantId}/invitations/cancel` | Tenant authority | Cancel pending invitations |
| `GET` | `/api/v1/tenants/{tenantId}/memberships` | Tenant authority | List memberships |
| `DELETE` | `/api/v1/tenants/{tenantId}/memberships/{membershipId}` | Tenant authority | End a membership |
| `GET` | `/api/v1/tenants/{tenantId}/workspaces` | Tenant scope | List accessible workspaces |
| `POST` | `/api/v1/tenants/{tenantId}/workspaces` | Workspace creation authority | Create a workspace |

### Workspace Administration — `/api/v1/tenants/{tenantId}/workspaces`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/memberships` | Workspace scope | List workspace members |
| `POST` | `/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/memberships` | Membership authority | Add an eligible tenant member |
| `DELETE` | `/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/memberships/{membershipId}` | Membership authority | Remove a workspace member |
| `GET` | `/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/roles` | Workspace scope | Read available roles |
| `PUT` | `/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/memberships/{membershipId}/roles` | Role management authority | Replace assigned workspace roles |

### Repository Grants — `/repository-grants`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/tenants/{tenantId}/repository-grants` | Tenant Owner | Read the tenant verification queue |
| `GET` | `/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/repository-grants` | Workspace scope | List visible grants |
| `GET` | `/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/repository-grants/{grantId}` | Workspace scope | Read one request or grant |
| `POST` | `/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/repository-grants` | Technical Lead | Request access for self or an eligible member |
| `POST` | `/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/repository-grants/{grantId}/verify` | Independent Tenant Owner | Verify the repository binding and request |
| `POST` | `/api/v1/tenants/{tenantId}/workspaces/{workspaceId}/repository-grants/{grantId}/revoke` | Revocation authority | Revoke a grant |

A Lead may delegate to an eligible Developer, Staff member or Manager in the same workspace. A pending request confers no repository permission. The requester cannot verify their own request.

### Provisioning & Platform Administration — `/api/v1/platform`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `POST` | `/api/v1/tenant-provisioning-requests` | Bearer | Submit a tenant provisioning request |
| `GET` | `/api/v1/tenant-provisioning-requests/me` | Bearer | Read the caller's requests |
| `GET` | `/api/v1/platform/tenant-provisioning-requests` | Platform Admin | Read the platform queue |
| `POST` | `/api/v1/platform/tenant-provisioning-requests/{requestId}/decisions` | Platform Admin | Decide a provisioning request |
| `POST` | `/api/v1/platform/tenants` | Platform Admin | Provision a tenant |
| `GET` | `/api/v1/platform/overview` | Platform Admin | Read the administration overview |
| `GET` | `/api/v1/platform/tenants` | Platform Admin | List tenants |
| `GET` | `/api/v1/platform/tenants/{tenantId}` | Platform Admin | Read tenant details |
| `PUT` | `/api/v1/platform/tenants/{tenantId}/status` | Platform Admin | Change tenant status |
| `GET` | `/api/v1/platform/identities` | Platform Admin | List identities |
| `GET` | `/api/v1/platform/identities/{identityId}` | Platform Admin | Read an identity |
| `PUT` | `/api/v1/platform/identities/{identityId}/status` | Platform Admin | Change identity status |
| `PUT` | `/api/v1/platform/identities/{identityId}/platform-admin` | Platform Admin | Manage the platform administrator assignment |
| `GET` | `/api/v1/platform/s01/audit-events` | Platform Admin | Read identity service audit events |

### Workload Authorization — Internal

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `POST` | `/internal/v1/auth/service-tokens` | Workload credentials | Obtain a scoped token for a service operation |
| `POST` | `/internal/v1/authorization/evaluate` | Workload | Evaluate current resource authority |

### Reserved Gateway Routes

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/tenants/current` | Reserved | Current tenant lookup |
| `GET` | `/api/v1/tenants/{tenantId}` | Reserved | Tenant detail through the tenant route |
| `PATCH` | `/api/v1/tenants/{tenantId}` | Reserved | Tenant metadata update |
| `GET` | `/api/v1/workspaces/{workspaceId}` | Reserved | Workspace detail by standalone workspace ID |
| `PATCH` | `/api/v1/workspaces/{workspaceId}` | Reserved | Workspace metadata update |

---

## Repository Integration Service (`:8082`)

[S02 OpenAPI](../contracts/openapi/s02-repository.yaml) · [Controllers](../backend/repository-integration-service/src/main/java/com/livingdocs/controller/)

### GitHub App Authorization — `/api/v1/integrations/github`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/integrations/github/authorization` | Authorized caller | Read GitHub authorization state |
| `GET` | `/api/v1/integrations/github/authorization/callback` | GitHub callback | Process the authorization redirect |
| `POST` | `/api/v1/integrations/github/authorization-contexts` | Bearer | Create a short-lived authorization context |
| `GET` | `/api/v1/integrations/github/authorization-contexts/{contextId}/installations` | Context owner | List installations available to the caller |
| `GET` | `/api/v1/integrations/github/authorization-contexts/{contextId}/installations/{installationId}/repositories` | Context owner | List repositories under the selected installation |
| `DELETE` | `/api/v1/integrations/github/authorization-contexts/{contextId}` | Context owner | Cancel the authorization context |

### Repository Connections — `/api/v1/workspaces/{workspaceId}/repository-connections`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/workspaces/{workspaceId}/repository-connections` | Workspace scope | List visible connections |
| `POST` | `/api/v1/workspaces/{workspaceId}/repository-connections` | Connection authority | Connect an authorized GitHub repository |
| `GET` | `/api/v1/repositories/{repositoryId}/connection` | Repository scope | Read the current connection |
| `POST` | `/api/v1/repositories/{repositoryId}/disconnections` | Connection authority | Disconnect the repository |
| `POST` | `/api/v1/repositories/{repositoryId}/reauthorizations` | Connection authority | Reauthorize an existing connection |

### Source Browser & Tracked Branches — `/api/v1/repositories/{repositoryId}`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/repositories/{repositoryId}/pull-requests` | Repository read | List pull requests |
| `GET` | `/api/v1/repositories/{repositoryId}/pull-requests/{prNumber}` | Repository read | Read a pull request by number |
| `GET` | `/api/v1/repositories/{repositoryId}/commits` | Repository read | List commits |
| `GET` | `/api/v1/repositories/{repositoryId}/tracked-branches` | Repository read | Read active refs and the configuration revision |
| `PUT` | `/api/v1/repositories/{repositoryId}/tracked-branches` | Tracking authority | Replace the complete tracked set |

**Tracked Branches Response**
```json
{
  "code": "TRACKED_BRANCHES_READ",
  "message": "Tracked branches read",
  "data": {
    "repositoryConnectionId": "00000000-0000-4000-8000-000000000001",
    "defaultBranch": "main",
    "trackedBranches": ["refs/heads/main"],
    "configRevision": "v1:1:4"
  }
}
```

**Update Request**
```json
{
  "expectedConfigRevision": "v1:1:4",
  "trackedBranches": ["refs/heads/main", "refs/heads/release"]
}
```

The examples use fictional values. Read the current revision before writing. Supply at most 100 distinct full refs. **An empty array disables tracking.** The default branch is not implicitly included. After a conflict, reload both the revision and the tracked set before submitting a reconciled update.

### Webhook Delivery — `/integrations/github`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `POST` | `/integrations/github/webhooks` | GitHub signature | Verify the delivery and admit eligible repository events |

A successful delivery does not imply a completed analysis. Follow the target ref and source SHA into the analysis job. Redelivery retains the provider delivery identity.

### Source Authority — Internal

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `POST` | `/internal/v1/repository-bindings/verify` | Workload | Check the current repository binding |
| `POST` | `/internal/v1/source/resolve` | Workload | Resolve the authorized target |
| `POST` | `/internal/v1/source/validate` | Workload | Validate the expected revision and source |
| `POST` | `/internal/v1/source/content` | Workload | Read permitted content at a pinned revision |

### Reserved Gateway Routes

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/repositories/{repositoryId}/source-events` | Reserved | Source event listing |
| `POST` | `/api/v1/repositories/{repositoryId}/resyncs` | Reserved | Manual resynchronization |
| `POST` | `/api/v1/repositories/{repositoryId}/rechecks` | Reserved | Manual source recheck |

---

## Source Intelligence Service (`:8083`)

[S03 OpenAPI](../contracts/openapi/s03-intelligence.yaml) · [Implementation](../backend/source-intelligence-service/)

### Analysis Jobs — `/api/v1/analysis-jobs`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/repositories/{repositoryId}/analysis-jobs` | Repository scope | List jobs for the repository |
| `GET` | `/api/v1/analysis-jobs/{jobId}` | Job read authority | Read job state and processing outcome |
| `GET` | `/api/v1/analysis-jobs/{jobId}/evidence` | Job read authority | Inspect the evidence behind the outcome |

### Drift Issues — `/api/v1/drift-issues`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/repositories/{repositoryId}/drift-issues` | Repository scope | List drift issues in scope |
| `GET` | `/api/v1/drift-issues/{driftIssueId}` | Issue read authority | Read the issue state |
| `GET` | `/api/v1/drift-issues/{driftIssueId}/evidence` | Issue read authority | Inspect supporting observations |

Check the job's target revision and evidence together. A completed job can have incomplete coverage. A preview cannot create an official version.

### Revalidation — Internal

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `POST` | `/internal/v1/revalidation/impact` | Workload | Evaluate the impact of source changes for revalidation |

### Reserved Gateway Routes

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `POST` | `/api/v1/analysis-jobs` | Reserved | Manual job creation |
| `POST` | `/api/v1/analysis-jobs/{jobId}/replay` | Reserved | Job replay |
| `GET` | `/api/v1/drift-issues/{driftIssueId}/history` | Reserved | Drift history |
| `GET` | `/api/v1/drift-issues/{driftIssueId}/suggestions` | Reserved | Suggestion listing |
| `POST` | `/api/v1/drift-issues/{driftIssueId}/dismiss` | Reserved | Manual dismissal |
| `POST` | `/api/v1/drift-issues/{driftIssueId}/suggestions/{suggestionId}/decisions` | Reserved | Suggestion decision |
| `GET` | `/api/v1/repositories/{repositoryId}/code-entities` | Reserved | Code entity inventory |
| `GET` | `/api/v1/repositories/{repositoryId}/dependencies` | Reserved | Dependency graph |
| `GET` | `/api/v1/repositories/{repositoryId}/drift-metrics` | Reserved | Drift metrics |
| `GET` | `/api/v1/repositories/{repositoryId}/drift-policy` | Reserved | Read drift policy |
| `PUT` | `/api/v1/repositories/{repositoryId}/drift-policy` | Reserved | Replace drift policy |

---

## Document Governance Service (`:8084`)

[Authoring OpenAPI](../contracts/openapi/s04-document.yaml) · [Review OpenAPI](../contracts/openapi/s04-document-review.yaml) · [Implementation](../backend/document-governance-service/)

### Collections & Templates — `/api/v1/workspaces/{workspaceId}`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/workspaces/{workspaceId}/collections` | Workspace read | List collections |
| `POST` | `/api/v1/workspaces/{workspaceId}/collections` | Collection authority | Create a collection |
| `GET` | `/api/v1/workspaces/{workspaceId}/templates` | Workspace read | List template summaries |
| `GET` | `/api/v1/templates/{templateId}` | Template read | Read a template |
| `POST` | `/api/v1/workspaces/{workspaceId}/templates` | Template authority | Create a typed template with structured sections |
| `PATCH` | `/api/v1/templates/{templateId}` | Template authority | Update permitted template fields |

### Documents & Versions — `/api/v1/documents`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/workspaces/{workspaceId}/documents` | Workspace scope | List visible documents |
| `POST` | `/api/v1/workspaces/{workspaceId}/documents` | Document author | Create a document in an authorized collection |
| `GET` | `/api/v1/documents/{documentId}` | Document read | Read document metadata |
| `GET` | `/api/v1/documents/{documentId}/versions` | Document read | List versions |
| `POST` | `/api/v1/documents/{documentId}/versions` | Document author | Create a version draft |
| `GET` | `/api/v1/document-versions/{versionId}` | Version read | Read version content and state |
| `GET` | `/api/v1/document-versions/{versionId}/evidence` | Version read | Inspect evidence |
| `PATCH` | `/api/v1/document-versions/{versionId}/content` | Document author | Edit draft content under revision control |
| `GET` | `/api/v1/documents/{documentId}/source-links` | Document read | Read source mappings |
| `PUT` | `/api/v1/documents/{documentId}/source-links` | Mapping authority | Replace the source link set |
| `POST` | `/api/v1/document-versions/{versionId}/revalidations` | Revalidation authority | Request source revalidation |
| `POST` | `/api/v1/document-versions/{versionId}/submit` | Document author | Submit the current draft for review |

### Staff Review — `/api/v1/review-queue`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/review-queue` | Staff review scope | List versions awaiting review |
| `GET` | `/api/v1/document-versions/{versionId}/review-context` | Review authority | Read the review context |
| `GET` | `/api/v1/document-versions/{versionId}/review-comments` | Review read | List comments |
| `POST` | `/api/v1/document-versions/{versionId}/review-comments` | Staff review authority | Add a review comment |
| `PATCH` | `/api/v1/document-versions/{versionId}/staff-edits` | Staff review authority | Apply a permitted prose correction |
| `POST` | `/api/v1/document-versions/{versionId}/staff-decisions` | Staff review authority | Record the review decision |
| `GET` | `/api/v1/document-versions/{versionId}/review-history` | Review read | Read decision history |

### Manager Approval & Publication — `/api/v1/approval-queue`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/approval-queue` | Manager scope | List versions awaiting approval |
| `GET` | `/api/v1/document-versions/{versionId}/approval-context` | Approval authority | Read the approval snapshot |
| `POST` | `/api/v1/document-versions/{versionId}/manager-decisions` | Eligible Manager | Record a final decision |
| `GET` | `/api/v1/document-versions/{versionId}/approval-history` | Approval read | Read approval history |
| `POST` | `/api/v1/document-versions/{versionId}/publish` | Publish authority | Publish the approved version |

Retain the exact ETag on operations requiring `If-Match`. A stale edit must be reconciled against the current text. An independent Manager can resume approval of a waiting version after obtaining verified access. Check the approved content hash and version ID before publication.

### Document Context & Candidate Admission — Internal

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `POST` | `/internal/v1/documents/context` | Workload | Read permitted published context |
| `POST` | `/internal/v1/documents/source-links/lookup` | Workload | Find source mappings for analysis |
| `POST` | `/internal/v1/document-candidates` | Workload | Validate a controlled draft request |
| `GET` | `/internal/v1/document-candidates/{operationId}` | Workload | Reconcile candidate admission by operation ID |

### Reserved Gateway Routes

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `GET` | `/api/v1/document-versions/{versionId}/changes` | Reserved | Version change listing |
| `GET` | `/api/v1/document-versions/compare` | Reserved | Server-side version comparison |
| `GET` | `/api/v1/document-versions/{versionId}/attribution` | Reserved | Dedicated attribution endpoint |
| `GET` | `/api/v1/document-versions/{versionId}/exports` | Reserved | Export history |
| `GET` | `/api/v1/collections/{collectionId}` | Reserved | Individual collection lookup |
| `GET` | `/api/v1/knowledge/linked-code-entities` | Reserved | Linked-code knowledge index |
| `POST` | `/api/v1/document-versions/{versionId}/regenerate` | Reserved | Version regeneration |
| `POST` | `/api/v1/document-versions/{versionId}/approval-assignments` | Reserved | Explicit approval assignment |
| `POST` | `/api/v1/document-versions/{versionId}/exports` | Reserved | Controlled Git export |
| `POST` | `/api/v1/knowledge/search` | Reserved | Knowledge search |
| `PATCH` | `/api/v1/documents/{documentId}/metadata` | Reserved | Document metadata update |
| `PATCH` | `/api/v1/collections/{collectionId}` | Reserved | Collection update |

---

## AI Service (`:8000`)

[S05 OpenAPI](../contracts/openapi/s05-ai.yaml) · [Self-hosted AI](ai.md)

### Indexing & Retrieval — Internal

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `POST` | `/internal/v1/ai/index-sync` | S03 workload | Admit or inspect an index synchronization |
| `POST` | `/internal/v1/ai/context/retrieval` | S03 workload | Retrieve authorized excerpts from current published content |

### AI Execution — `/internal/v1/ai/executions`

| Method | Endpoint | Auth | Description |
|---|---|---|---|
| `POST` | `/internal/v1/ai/executions` | S03 workload | Admit a request with an idempotency key |
| `GET` | `/internal/v1/ai/executions/{executionId}` | S03 workload | Read the execution state |
| `GET` | `/internal/v1/ai/executions/{executionId}/result` | S03 workload | Read the validated assessment when available |
| `POST` | `/internal/v1/ai/executions/{executionId}/cancel` | S03 workload | Request cancellation before completion |

**Execution Status Response**
```json
{
  "executionId": "00000000-0000-4000-8000-000000000002",
  "jobId": "00000000-0000-4000-8000-000000000003",
  "attemptId": "attempt-1",
  "taskKind": "DOCUMENT_UPDATE_SUGGESTION",
  "status": "QUEUED",
  "attempts": 0,
  "deadlineAt": "2026-12-01T10:05:00Z",
  "createdAt": "2026-12-01T10:00:00Z",
  "startedAt": null,
  "updatedAt": "2026-12-01T10:00:00Z",
  "finishedAt": null,
  "reasonCode": null,
  "correlationId": "00000000-0000-4000-8000-000000000004"
}
```

**Cancellation Request**
```json
{
  "reason": "SOURCE_SUPERSEDED"
}
```

Admission returns HTTP 202 for pending work. A terminal replay can return 200. Preserve the execution ID, original body and idempotency key. Poll within the request deadline. An inconclusive assessment does not authorize an edit.

---

## Common Response Format

Ordinary S01–S04 JSON operations return a stable code, a human-readable message and typed data. Token values in these examples are placeholders.

```json
{
  "code": "LOGIN_SUCCEEDED",
  "message": "Login completed",
  "data": {
    "accessToken": "<redacted>",
    "tokenType": "Bearer",
    "expiresIn": 900
  }
}
```

**Error Response**
```json
{
  "type": "about:blank",
  "title": "Too many requests",
  "status": 429,
  "detail": "Too many login attempts",
  "instance": "urn:uuid:40000000-0000-4000-8000-000000000005",
  "code": "LOGIN_RATE_LIMITED",
  "correlationId": "example-correlation-429"
}
```

Use the stable code for application logic and the correlation ID for diagnosis. The RFC 9457 body uses `application/problem+json`. Redirects, empty responses, provider callbacks and S05 models follow their own contracts.

| HTTP status | Client behavior |
|---|---|
| 400 / 422 | Check input structure and business validation. |
| 401 / 403 | Check session validity and current authority independently. |
| 404 | Check visibility within scope before assuming deletion. |
| 409 / 412 | Reconcile revisions or idempotency conflicts before retrying. |
| 429 | Respect the retry window. |
| 503 | Inspect dependency health and reconcile any uncertain write. |

---

## OpenAPI / Swagger

Use the [OpenAPI directory](../contracts/openapi/) and [route inventory](../contracts/openapi/sprint3-route-inventory.json) for schemas, paging parameters and required headers. Runtime Swagger availability depends on the service profile. Keep internal specifications private.

```bash
python3 -B scripts/validate_gateway_openapi.py
python3 -B scripts/validate_liv151_authorization.py
```

The checks validate static alignment. Use the [testing guide](testing.md) and [Postman collections](../tests/postman/) to verify real authorization, response bodies and conflict handling.
