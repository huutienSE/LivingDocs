# Backend services

The four Java services use Java 21, Spring Boot and separate PostgreSQL schemas. The [Gateway](../infrastructure/api-gateway/README.md) and [AI service](../ai-service/README.md) build independently.

| Service | Authority | Schema |
| --- | --- | --- |
| S01 Identity and Organization | Sessions, identity, tenant and workspace membership, role and repository grants | identity |
| S02 Repository Integration | GitHub App connections, tracked refs, pinned snapshots and webhook admission | repository |
| [S03 Source Intelligence](source-intelligence-service/README.md) | Analysis jobs, evidence, drift and reconciliation | intelligence |
| [S04 Document Governance](document-governance-service/README.md) | Templates, authoring, review, approval and publication | document |

## Access and persistence

Registration alone grants no workspace or repository access. A Technical Lead may request a grant for themselves or an eligible Developer, Staff member or Manager in their workspace. S01 verifies the actor, active membership and repository binding separately. A pending request cannot authorize business operations. An authorized independent Owner must verify it. Operator CLI provisioning is separate.

Use each service's runtime role for application access and a separate migrator for Flyway. Never edit applied migrations. Verify tenant scope under the runtime role, including connection reuse. The [Compose runbook](../infrastructure/docker/README.md) covers first-time prerequisites and restricted operator access.

## Build and verify

From a service directory run `./mvnw -B -ntp clean verify`. Database integration tests require Docker. Review skipped cases and fixture prerequisites before reporting coverage. Follow [local setup](../docs/local-setup.md) for private settings and [testing](../docs/testing.md) for cross-service checks.
