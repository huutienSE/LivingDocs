# Self-hosted AI and source intelligence

LivingDocs uses a local language model to answer a narrow question. **Does the verified code change contradict a specific passage in the published document?** A useful result identifies the passage, cites the change and proposes an edit that a reviewer can inspect.

[Architecture](#architecture) · [Retrieval](#retrieval-and-indexing) · [Generation](#grounded-generation) · [Setup](#running-the-local-stack) · [Verification](#verification-and-diagnosis)

## Why self-host the models?

Running embeddings and inference through Ollama lets the operator choose model artifacts and keep model requests on the configured infrastructure. The trade-off is operational responsibility for memory, cold starts, concurrent requests, model storage and upgrades. GitHub access and webhook delivery still require external connectivity.

The pipeline combines static analysis, retrieval and inference. Indexing documents does not train or fine-tune Qwen.

## Architecture

```mermaid
flowchart TD
    Source[S02 pinned source snapshots] --> Parser[S03 JavaParser and Babel]
    Parser --> Facts[Verified facts and source coverage]
    Facts --> API[S05 FastAPI]
    API --> Queue[(PostgreSQL jobs and executions)]
    Queue --> Index[Index worker]
    Index -->|Scoped snapshot request| Gov[S04 published document]
    Gov --> Gate[Data gate and section chunking]
    Gate --> BGE[BGE-M3 via Ollama]
    BGE --> Vectors[(pgvector)]
    Queue --> Worker[Execution worker]
    Vectors -->|Scoped excerpts| Worker
    Worker --> Qwen[Qwen via Ollama]
    Qwen --> Check[Validate claims and edits]
    Check --> Result[(Execution result)]
    Result -->|Status and result API| S03[S03 draft worker]
    S03 --> Preview[Preview only]
    S03 -->|Eligible official request| Draft[S04 controlled draft]
    Draft --> Review[Human review and publication]
```

The diagram follows data dependencies. Indexing and execution are separate jobs. An execution may use an already current index. Kafka delivers repository events to S03. S03 uses the [internal HTTP contract](../contracts/openapi/s05-ai.yaml) to request S05 work and read its outcome.

| Component | Responsibility | Implementation |
| --- | --- | --- |
| S03 | Establish source authority, currentness, coverage and candidate eligibility | [Analysis service](../backend/source-intelligence-service/) |
| S05 API | Authorize workloads, admit requests and expose status | [FastAPI application](../ai-service/app/main.py) |
| Index worker | Synchronize eligible published context | [Index worker](../ai-service/app/index_worker.py) |
| Execution worker | Claim a job, enforce the available time budget and validate results | [Execution worker](../ai-service/app/execution_worker.py) |
| PostgreSQL and pgvector | Store scoped context, embeddings, job state and results | [Database design](database.md) |
| Ollama | Serve the embedding and generation models over private HTTP in local Compose | [Compose configuration](../infrastructure/docker/compose.yaml) |

## From source code to evidence

S02 supplies the base and head revisions. S03 parses supported Java and JavaScript/JSX sources without executing repository code. It distinguishes production sources from tests and associates observations with revision, file, symbol and line range.

A parser can identify a changed call site without proving what the application does at runtime. S03 must connect the supported observations to the linked document section. For example, changing a trigger from a screen effect to a button callback can contradict an instruction about when a request starts. It does not establish a new persistence guarantee.

Three outcomes matter to reviewers.

- **Insufficient evidence.** The source mapping or structural facts do not support a conclusion. Retain the gap.
- **Preview.** A pull request may produce proposed edits for inspection. It cannot create an official draft.
- **Official candidate.** An eligible tracked push may produce a controlled draft after S03 and S04 validate the request. Staff review and Manager approval remain mandatory.

## Retrieval and indexing

### Authorized snapshot

S05 requests a published snapshot from S04 under workload authority. The index tracks the binding revision, document identity and snapshot fingerprint. Reusing a synchronization key reads the existing request. A different version requires its own request identity.

If an authority service is unavailable, retrieval fails closed. A timeout does not prove that a document was deleted.

### Data gate

The [data gate](../ai-service/app/data_gate.py) normalizes input for inspection and checks known credential, personal-data and unsafe markup patterns. It retains Markdown section paths while splitting bounded chunks.

| Input | Current limit |
| --- | ---: |
| Source content | 262,144 bytes |
| Individual chunk | 2,048 bytes |
| Chunks | 256 |
| Assembled model prompt | 6,500 bytes |
| Provider response | 16,384 bytes |

These are separate limits. Passing the source limit does not guarantee that every excerpt fits the generation prompt. Byte limits differ from model token limits. Pattern matching cannot identify every form of sensitive information.

### Embeddings and ranking

The [embedding client](../ai-service/app/context_clients.py) checks `bge-m3:latest` against its configured digest. It submits batches of two texts to `/api/embed`. Each vector has 1,024 dimensions.

The [retrieval query](../ai-service/app/context_repository.py) restricts eligible chunks by tenant, workspace, repository, snapshot fingerprints, binding and policy versions. Cosine distance orders matches, with the chunk ID breaking ties. A high similarity score cannot authorize access or establish factual correctness.

## Grounded generation

### Prompt selection

The [execution service](../ai-service/app/execution_service.py) records prompt and result schema versions. Different evidence types call for different instructions.

| Prompt version | Intended comparison | Editing boundary |
| --- | --- | --- |
| `s05-execution-prompt-v5` | Compare observed values against exact published excerpts, including supported route changes | Cite the original quote and supplied fact. Preserve unrelated section text. |
| `s05-execution-trigger-v1` | Compare a documented UI trigger with a verified change in call location | Restrict the edit to the supported trigger phrase. |
| `s05-execution-chain-v2` | Compare several identified quotes with a verified sequence of behavioral facts | Propose short replacements in the original language, retaining Markdown emphasis. |

The [Ollama client](../ai-service/app/llm_client.py) treats supplied text as untrusted data. It sends a structured response schema to `/api/chat`. The server checks references and output constraints before a result can be used. A plausible explanation or a confidence score cannot substitute for a matching citation.

The model can report a mismatch, consistency or an inconclusive assessment. A mismatch without a safe replacement is still useful evidence. Reviewers should inspect changes to quoted text, formatting and unaffected business rules separately.

### Execution lifecycle

```mermaid
sequenceDiagram
    participant S03
    participant API as S05 API
    participant DB as AI database
    participant W as Execution worker
    participant M as Ollama
    S03->>API: Submit scoped execution and idempotency key
    API->>DB: Persist request or identify replay
    API-->>S03: Execution ID and state
    W->>DB: Claim eligible work with a lease
    W->>M: Send bounded evidence and response schema
    M-->>W: Structured model reply
    W->>W: Validate output and remaining authority
    W->>DB: Store outcome under the active lease
    S03->>API: Read status and available result
    API-->>S03: Assessment or terminal reason
```

Queue time consumes the caller's deadline. The worker must also respect its lease. Retrying an uncertain submission with a different identity can create unrelated work. Preserve the original execution ID and idempotency key when reconciling a request.

## Running the local stack

### 1. Prepare an isolated installation

Follow [local setup](local-setup.md) through database provisioning and S05 Flyway validation. The commands below assume the same shell, the `ld_compose` function defined there and the approved private environment file. Verify the project and volume identities before starting anything. Skip startup commands when inspecting an existing installation.

Prepare S01 workload registration for scoped index synchronization, retrieval and execution operations from S03. S05 needs the authorized document-context read operation on S04. Keep the worker database logins separate. Mount `s05.secret` read-only from the private S05 secrets directory. See the [service runbook](../ai-service/README.md) for individual grants.

### 2. Verify model artifacts

Check VM disk space and available memory first. Model downloads require network access and persistent storage. Start the local provider and inspect the cache.

```bash
ld_compose --profile ai up -d ollama
ld_compose --profile ai exec -T ollama ollama list
```

On a new installation only, obtain missing approved models. Pulling a mutable tag may change the artifact behind it. Preserve known-good model versions during upgrades.

```bash
ld_compose --profile ai exec -T ollama ollama pull bge-m3:latest
ld_compose --profile ai exec -T ollama ollama pull qwen2.5-coder:7b-instruct
```

Read full digests on the default loopback port. Substitute the actual host port if customized.

```bash
curl -fsS http://127.0.0.1:11434/api/tags | python3 -c '
import json, sys
models = {m["name"]: m["digest"] for m in json.load(sys.stdin)["models"]}
for name in ("bge-m3:latest", "qwen2.5-coder:7b-instruct"):
    print(name, models[name])
'
```

Compare both values against the approved artifacts before recording them in the private configuration. An abbreviated model ID from the CLI is insufficient. Stop on an unexplained change.

### 3. Configure services

| Setting | Purpose |
| --- | --- |
| `S05_BGE_MODEL_DIGEST` and `S05_LLM_MODEL_DIGEST` | Full approved digests for embedding and generation |
| `S05_OLLAMA_BASE_URL` | Defaults to `http://ollama:11434` inside Compose |
| `S05_INDEX_ENABLED` and `S05_EXECUTION_ENABLED` | Independently enable indexing and execution. Both default to false. |
| `S05_INDEX_IMAGE` | Image used by **both** workers. Match the reviewed AI API image ID. |
| `S05_DB_SSLMODE` and `S05_FLYWAY_URL` | PostgreSQL trust settings. The default uses hostname verification. |
| `S05_S01_BASE_URL`, `S05_S01_JWKS_URI` and `S05_S04_BASE_URL` | Authority, key discovery and published context endpoints |
| `S03_AI_ENABLED` and `S03_S05_BASE_URL` | Enable the caller and point it to the private S05 API |
| `S03_AI_BEHAVIOR_MODE` | Defaults to `OFF`. Use `PREVIEW_ONLY` for previews. `OFFICIAL_ENABLED` requires explicit approval for draft creation. |
| `S03_AI_DEADLINE_SECONDS` and `S05_EXECUTION_MAX_SECONDS` | Each defaults to 300 seconds. They are overlapping constraints. |

Configure trusted endpoints and CA mounts together. Keep any permitted local HTTP exception confined to the isolated environment. Never publish Ollama, worker metrics or the AI database through a webhook tunnel.

### 4. Start reviewed images

After building the images in the setup guide, check that the private environment selects the correct worker image. Ensure no jobs are active before replacing existing workers. The following startup is for the prepared fixture.

```bash
ld_compose --profile platform --profile s05-index --profile s05-execution config --quiet
ld_compose --profile platform --profile s05-index --profile s05-execution up -d --no-build --pull never ai-service s05-index-worker s05-execution-worker
ld_compose --profile '*' ps
```

Start S03 with the reviewed caller configuration as part of the [service startup](local-setup.md#3-build-and-start-services). Avoid starting the Flyway job unintentionally.

## Verification and diagnosis

On the default local API port, check the process and database prerequisites separately.

```bash
curl -fsS http://127.0.0.1:8000/health
curl -fsS http://127.0.0.1:8000/ready
ld_compose --profile ai exec -T ollama ollama ps
```

`/ready` checks the index job table and, when execution is configured, the execution table. It does not run inference. Verify both worker scrape targets, then use an authorized fixture to trace a published snapshot through retrieval, execution and a human-readable suggestion.

| Observation | Inspect before retrying |
| --- | --- |
| Provider unavailable | Service DNS, model presence, digest pin, trust configuration and memory pressure |
| No relevant context | Publication state, source binding, requested version and index job outcome |
| Policy rejection | Input size, prohibited content and scope. Never disable the gate to obtain a result. |
| Execution timed out | Queue age, lease, remaining caller deadline and model load time |
| Inconclusive result | Coverage, cited excerpts and whether the observed facts actually contradict the text |
| Successful preview without a draft | Event kind and behavior mode. A preview cannot publish or create an official draft. |

### Capacity and measured behavior

Compose defaults to one loaded model and one parallel Ollama request. The generation client requests `keep_alive: 0`. Releasing Qwen frees memory but can add cold-start time to the next request. Measure queueing and provider latency separately using worker metrics, including `livingdocs_ai_execution_provider_seconds`.

In the accepted speaking-practice scenario, the change introduced resuming an unfinished session across 11 files. Submission and scoring stayed unchanged. The observed inference took **130.006 seconds**, push to draft took **279.777 seconds**, and publication to resolution took **4.353 seconds**. These measurements describe one run. They do not establish sustained throughput or an SLA.

See [acceptance evidence](evidence.md), [testing](testing.md) and [operations](operations.md) for the verification boundaries.
