# 📚 LivingDocs — AI-Assisted Documentation Platform

<p align="center">
  <img src="https://img.shields.io/badge/Java-21-orange?style=for-the-badge&amp;logo=openjdk" alt="Java 21" />
  <img src="https://img.shields.io/badge/Spring_Boot-4.1.1-6DB33F?style=for-the-badge&amp;logo=springboot&amp;logoColor=white" alt="Spring Boot 4.1.1" />
  <img src="https://img.shields.io/badge/React-18-61DAFB?style=for-the-badge&amp;logo=react" alt="React 18" />
  <img src="https://img.shields.io/badge/FastAPI-Python_3.12-009688?style=for-the-badge&amp;logo=fastapi" alt="FastAPI on Python 3.12" />
  <img src="https://img.shields.io/badge/Kafka-Event_Driven-231F20?style=for-the-badge&amp;logo=apachekafka" alt="Apache Kafka" />
  <img src="https://img.shields.io/badge/PostgreSQL-pgvector-4169E1?style=for-the-badge&amp;logo=postgresql&amp;logoColor=white" alt="PostgreSQL and pgvector" />
  <img src="https://img.shields.io/badge/Ollama-Qwen_2.5-5745BC?style=for-the-badge&amp;logo=ollama" alt="Qwen via Ollama" />
  <img src="https://img.shields.io/badge/CI-GitHub_Actions-2088FF?style=for-the-badge&amp;logo=githubactions&amp;logoColor=white" alt="GitHub Actions" />
</p>

---

## Problem & Solution

**Problem:** A pull request changes when a feature runs, but its endpoint and request format stay the same. The application passes its tests while the user guide still describes the old behavior. Finding every affected passage becomes a manual review task.

**Solution:** **LivingDocs links document sections to source code** and checks them against GitHub changes. It extracts evidence from Java and JavaScript/JSX, retrieves the relevant published text and proposes an edit using a self-hosted language model. After human review and publication, it checks whether the update actually resolves the discrepancy.

> **In practice** — A change across 11 files introduced the ability to resume an unfinished speaking session. LivingDocs proposed an update to the linked guide while preserving the existing submission and scoring rules. The team approved and published version 2, and LivingDocs marked the original discrepancy resolved. [View the engineering evidence →](docs/evidence.md)

---

## Architecture Overview

LivingDocs runs **five microservices behind a reactive API Gateway**. The Gateway routes browser requests to four domain services. The fifth service handles private AI workloads. Kafka carries repository and publication events so that a webhook request can finish before analysis and inference complete.

```mermaid
flowchart LR
    GH[GitHub] -->|Webhook| GW[API Gateway]
    UI[React client] --> GW
    GW --> ID[Identity and access]
    GW --> Repo[Repository integration]
    GW --> Docs[Document governance]
    GW --> Analysis[Source intelligence]
    Repo -->|Source change| K[(Kafka)]
    K -->|Analyze or reconcile| Analysis
    Analysis -->|Pinned source| Repo
    Analysis -->|Verified facts| AI[AI service]
    AI -->|Proposed edit| Analysis
    Analysis -->|Eligible draft| Docs
    Docs -->|DocumentPublished| K
```

> 🔗 [View the full architecture, data flows and sequence diagrams →](docs/architecture.md)

---

## Technology Stack

### Backend
| Technology | Version | Purpose |
|---|---|---|
| Java | 21 | Domain services and Gateway |
| Spring Boot | 4.1.1 | Application configuration, HTTP APIs and service health |
| Spring Cloud Gateway | Spring Cloud 2025.1.3 | Method and path routing, JWT checks and CORS |
| Spring Security | Boot-managed | User authentication and workload authorization |
| Spring Data JPA / Hibernate | Boot-managed | Transactional persistence |
| JavaParser | 3.28.2 | Java syntax trees and source positions |
| Node.js / Babel Parser | 24.22.2 / 7.29.17 | Isolated JavaScript and JSX analysis |
| Python / FastAPI | 3.12 / 0.143.1 | AI context and execution APIs |

### Frontend
| Technology | Purpose |
|---|---|
| React 18 and TypeScript | Workspace administration, document authoring, review and approval |
| Vite 6 | Development server, API proxy and production bundles |
| TanStack Query | Server state and request caching |
| React Hook Form | Form state and validation |

### AI & Analytics
| Technology | Purpose |
|---|---|
| BGE-M3 | Represent published document sections as 1,024-dimensional embeddings |
| pgvector | Retrieve relevant text within the authorized repository scope |
| Qwen 2.5 Coder 7B Instruct | Compare cited source facts with published passages and suggest edits |
| Ollama | Run both models on self-hosted infrastructure |

### Infrastructure
| Technology | Purpose |
|---|---|
| PostgreSQL 17 and Flyway | Service-owned schemas, row-level security and versioned migrations |
| Apache Kafka 4.1.2 | Repository event delivery and publication reconciliation |
| Redis 8.2 | Login and session rate limits |
| Docker Compose | Reproducible service configuration and private networking |
| Kubernetes | Gateway replica, routing and recovery exercises |
| Prometheus and Grafana | Service metrics, dashboards and alert rules |

### DevOps & Quality
| Technology | Purpose |
|---|---|
| GitHub Actions | Pull request checks and manual package verification |
| JUnit and Testcontainers | Java service and database integration tests |
| Vitest | Frontend regression tests |
| Python unittest | AI, contract and infrastructure tests |
| Postman and Newman | HTTP workflows and authorization assertions |
| OpenAPI and JSON Schema | HTTP and Kafka contract validation |

---

## Microservices Breakdown

| Service | Port | Database | Responsibilities |
|---|---|---|---|
| **[API Gateway](infrastructure/api-gateway/)** | 8080 | — | Public routing, token validation and browser origin checks |
| **[Identity & Organization](backend/identity-organization-service/)** | 8081 | `livingdocs` / `identity` | Sessions, tenants, workspaces, roles and repository grants |
| **[Repository Integration](backend/repository-integration-service/)** | 8082 | `livingdocs` / `repository` | GitHub App connections, tracked branches, webhooks and pinned source |
| **[Source Intelligence](backend/source-intelligence-service/)** | 8083 | `livingdocs` / `intelligence` | Analysis jobs, structural facts, drift detection and reconciliation |
| **[Document Governance](backend/document-governance-service/)** | 8084 | `livingdocs` / `document` | Collections, templates, version history, review, approval and publication |
| **[AI Service](ai-service/)** | 8000 | `livingdocs_ai` / `ai` | Index synchronization, retrieval, model execution and validation |

> 🔗 [API Documentation](docs/api.md) · [Database Documentation](docs/database.md) · [Self-Hosted AI](docs/ai.md)

---

## Key Features

- **Source-linked authoring:** Attach document sections to files or methods at a known revision.
- **Pull request preview:** Inspect a proposed change before merging, without creating an official document version.
- **Behavioral drift detection:** Trace supported changes across Java and JavaScript/JSX using source paths, symbols and line ranges.
- **Evidence-backed AI edits:** Compare exact published excerpts with verified facts. Leave uncertain cases open for review.
- **Human approval:** A Developer submits a version, Staff review it and an eligible Manager makes the final decision.
- **Approval continuity:** A reviewed version can wait for an independent Manager without losing the reviewed content.
- **Publication reconciliation:** Match published source coverage to the original discrepancy before marking it resolved.
- **Tenant isolation:** Combine service authorization, repository grants and scoped database access.
- **Event recovery:** Reuse admitted work on duplicate delivery and preserve pending offsets during infrastructure failures.

---

## CI/CD Pipeline

> 🔗 [View workflows, quality gates and image provenance →](docs/devops.md)

```text
Pull request or push
        │
        ▼
┌─────────────────────────────────────────────────┐
│ Stage 1 · Continuous integration                │
│  1. Run applicable Java, frontend and AI tests   │
│  2. Check HTTP authorization and API contracts  │
│  3. Validate Compose, monitoring and secrets    │
│  4. Retain sanitized results for review         │
└───────────────────────┬─────────────────────────┘
                        │ Reviewed revision
                        ▼
┌─────────────────────────────────────────────────┐
│ Stage 2 · Manual package verification           │
│  1. Match the requested SHA to the checkout     │
│  2. Build seven Linux ARM64 application images  │
│  3. Check image identity and archive checksums  │
└───────────────────────┬─────────────────────────┘
                        │ Operator approval
                        ▼
             Manual self-hosted deployment
```

Path filters determine which checks run. The hosted packaging workflow does not publish images or deploy to the operator's machine.

---

## Deployment Strategy

### Development & Integration
- Docker Compose runs the services, workers, data stores and monitoring profiles.
- The browser connects through the Gateway. Only the signed webhook route needs external reachability for GitHub delivery.
- Separate fixtures exercise database restore, alert delivery and Gateway recovery.

### Self-Hosted Core Release
- The initial release targets Linux ARM64 containers on Apple Silicon. Images carry the source revision, version and build input digest.
- The package smoke test covers the frontend and Gateway. Kubernetes acceptance covers two Gateway replicas on one node.
- Full installation and recovery still require verification on the final build. Knowledge search, controlled Git export and document version rollback remain outside Core.

> 🔗 [Deployment guide](docs/deployment.md) · [Operations and recovery](docs/operations.md)

---

## Project Structure

```text
LivingDocs/
├── .github/workflows/                    # CI and manual packaging
├── frontend/                             # React and TypeScript
├── backend/
│   ├── identity-organization-service/     # S01
│   ├── repository-integration-service/    # S02
│   ├── source-intelligence-service/       # S03
│   └── document-governance-service/       # S04
├── ai-service/                           # S05
│   ├── app/                              # API, retrieval and workers
│   ├── migrations/                       # AI index and execution schema
│   └── tests/
├── contracts/
│   ├── openapi/                          # HTTP specifications
│   └── events/                           # Kafka schemas and fixtures
├── infrastructure/
│   ├── api-gateway/
│   ├── database/                         # Bootstrap, operators and role scripts
│   ├── docker/                           # Compose and optional overrides/
│   ├── kubernetes/                       # Gateway acceptance
│   └── monitoring/
├── scripts/                              # Validation and packaging
├── tests/
│   ├── acceptance/
│   ├── contracts/
│   ├── infrastructure/
│   ├── e2e/
│   ├── security/
│   └── postman/                          # Ten API modules and a shared CLI
└── docs/                                 # Architecture and operating guides
```

---

## Setup Instructions

See [Testing LivingDocs](docs/testing.md) for offline checks, the Postman CLI and isolated acceptance fixtures.

### Prerequisites
- Git, Docker with Compose v2 and OpenSSL
- Java 21, Node.js 22 for the frontend and Python 3.12 for S05
- A GitHub App and an authorized fixture repository for live webhook flows
- Adequate Docker storage and memory for local inference when AI is enabled

### Local Development

```bash
# 1. Clone the repository
git clone https://github.com/huutienSE/LivingDocs.git
cd LivingDocs
git rev-parse HEAD

# 2. Prepare private settings, storage and database roles using docs/local-setup.md
# 3. Start the selected services using the same Compose project and env file
# 4. Once the Gateway is reachable, start the browser client from the repo root
cd frontend
npm ci
npm run dev
```

Follow the [fresh installation guide](docs/local-setup.md) for steps 2 and 3. For an existing installation use the [Compose runbook](infrastructure/docker/README.md). The [model setup guide](docs/ai.md#running-the-local-stack) covers Ollama, model digests and workers.

### Service Ports (Local)
| Service | URL |
|---|---|
| Web client | http://localhost:3000 |
| API Gateway | http://127.0.0.1:8080 |
| Identity & Organization | http://127.0.0.1:8081 |
| Repository Integration | http://127.0.0.1:8082 |
| Source Intelligence | http://127.0.0.1:8083 |
| Document Governance | http://127.0.0.1:8084 |
| AI health | http://127.0.0.1:8000/health |
| Ollama | http://127.0.0.1:11434 |
| Prometheus | http://127.0.0.1:9090 |
| Grafana | http://127.0.0.1:3001 |

These are local development defaults. TLS overlays and custom host ports can change them. Keep management and model endpoints private.

### Running Tests

```bash
# From the repository root, with Docker and language dependencies available
(cd backend/source-intelligence-service && ./mvnw -B -ntp clean verify)
(cd frontend && npm test && npm run typecheck && npm run build)
(cd ai-service && python3 -m unittest discover -s tests -v)
python3 -B scripts/test_core_release.py
```

See [Testing](docs/testing.md) for database fixtures and manual acceptance runners. Review [Contributing](CONTRIBUTING.md), [Security](SECURITY.md) and the [Changelog](CHANGELOG.md) before submitting changes.

---

## License

LivingDocs is distributed under the [MIT License](LICENSE).
