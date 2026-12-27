# LivingDocs

LivingDocs helps engineering teams keep documentation aligned with the code it describes. It connects to GitHub, analyzes supported source changes, and can propose documentation updates grounded in source facts and existing document content. Staff review the work and an eligible Manager approves it before publication.

## Core Release scope

The local Core candidate targets Apple Silicon. Development uses the regular Compose
stack. The [packaging and recovery checks](docs/local-setup.md#local-core-package-check)
use seven Linux ARM64 images and a separate, loopback-only frontend and Gateway.
See [verification limits](docs/evidence.md#local-core-packaging) before using these results.

- Connect GitHub repositories, verify repository access, and configure tracked branches.
- Create documents and templates, link documents to source, and manage versioned drafts.
- Review with separate Developer, Staff, and Manager roles, then publish a governed document version.
- Process repository events asynchronously, inspect drift and evidence, and evaluate eligible updates with S05. GitHub PR preview is separate from official tracked-branch processing.
- Inspect service health, Kafka admission retries, and CI evidence without exposing business payloads.

The project is in Core Release acceptance. See the [engineering evidence index](docs/evidence.md) for verified results and remaining gates. Production deployment, scaling, recoverability and the full MVP have separate acceptance criteria.

## Quick start

You need Git, Java 21, Node.js 22, Python 3.12, Docker with Compose v2, and OpenSSL. The CPU-only AI runtime also needs enough memory for the configured Qwen and embedding models.

1. Clone the repository and check out the commit you want to verify. Record it with `git rev-parse HEAD`.
2. Follow the [fresh local setup guide](docs/local-setup.md) to prepare a new Compose project, an explicitly named PostgreSQL volume, database roles, and secret mounts. Provision and validate the migrations before exercising API flows.
3. Start the browser client after the Gateway is reachable.

```bash
cd frontend
npm ci
npm run dev
```

Open the Vite URL printed in the terminal. The development proxy forwards `/api` to `http://127.0.0.1:8080` by default. GitHub and Google browser OAuth require a trusted HTTPS certificate and matching callback URLs.

The [architecture guide](docs/architecture.md) covers the service boundaries and both Golden Flows. The [Compose runbook](infrastructure/docker/README.md) covers profile options and existing installations. The [API catalog](contracts/openapi/README.md) includes implementation and candidate contract states.

## Architecture and stack

| Area | Technology and responsibility |
| --- | --- |
| Frontend | React and TypeScript with Vite. Repository management, authoring, review and approvals. |
| Gateway | Spring Cloud Gateway. Routes public requests and verifies S01-issued JWTs. |
| S01–S04 | Java 21 and Spring Boot 4.1.1. Identity, repository authority, source analysis, and document governance. |
| S05 | Python 3.12 and FastAPI. Scoped retrieval, model execution and grounded-output validation. |
| Data and events | PostgreSQL 17 with Flyway and row-level security, pgvector, Kafka 4.1.2 and Redis 8.2. |
| Source and AI | JavaParser, BGE-M3 embeddings and Qwen 2.5 Coder via Ollama. |
| Operations | Docker Compose, Prometheus, Grafana and GitHub Actions. |

Backend services, the Gateway and S05 are built independently. The principal directories are `frontend/`, `backend/`, `ai-service/`, `infrastructure/`, `contracts/` and `tests/`.

## Testing

```bash
cd frontend
npm test
npm run typecheck
npm run build
```

Use `./mvnw -B -ntp clean verify` inside a Java module. The database-backed suites require Docker. Use `python -m unittest discover -s tests -v` from `ai-service/` after installing its dependencies. The S05 PostgreSQL suite runs against a separate pgvector fixture. GitHub Actions publishes sanitized reports for Java, frontend, S05, Newman and infrastructure checks.

## Known limitations

- Knowledge Search, the linked-code index, Controlled Git Export and governed document rollback are outside the Core Release.
- Manual resync, analysis trigger/replay and drift-policy editing are deferred. The CLI and runtime runbooks document supported maintenance operations.
- Source analysis covers Java and supported JavaScript/JSX patterns. Parsing a file alone does not establish behavioral coverage. Proposals require verified source bindings and human review.
- One tracked-branch change completed the [Golden Flow 2 acceptance scenario](docs/evidence.md). Deployed alert delivery, infrastructure recovery, performance targets and Kubernetes require separate verification.

## Contributing and security

Read [Contributing](CONTRIBUTING.md), [Security](SECURITY.md) and the [Changelog](CHANGELOG.md). This project is distributed under the [MIT License](LICENSE).
