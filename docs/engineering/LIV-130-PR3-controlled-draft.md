# LIV-130 PR3 · Controlled Draft orchestration

## Runtime path

```mermaid
flowchart LR
  GH[GitHub event] --> O[S02 outbox]
  O --> K[Kafka]
  K --> A[S03 AST analysis]
  A -->|same PostgreSQL commit| W[S03 AI work checkpoint]
  W --> C[S05 scoped context and durable execution]
  C --> P[Scoped PR preview]
  C -->|eligible official tracked event| D[S04 Controlled Draft]
  D --> H[Developer, Staff, Manager and Publish]
```

S03 records the work with the fenced AST result in V4. The worker claims it
with a short database lease. Each remote call runs outside the database
transaction. The immutable C3 request is saved before first admission.
API-165 lookup precedes API-164 on every execution retry. API-169 synchronizes
only the pinned Published version within the same orchestration deadline.
S05 owns provider retries. The original execution ID and outbound key
survive S03 restarts. C4 uses a separate, preassigned operation ID and
checks API-161 before attempting API-160.

The S03 parser projects an explicit literal Spring route on an unambiguous
method in a top-level REST controller. The two route literals and source
ranges come from verified C2 snapshots. S04 mapping must identify one
Published method and S05 retrieval must identify one section containing
the old method and route. Ambiguous mappings, incomplete coverage,
unsupported changes such as condition–return relationships, and missing
context are surfaced as inconclusive or blocked. Changes involving composed
annotations or class route prefixes are outside the supported projection.

## C4 trust and API handoff

| API | Exact workload operation | Normal result |
| --- | --- | --- |
| POST `/internal/v1/document-candidates` | `workload:s03`, `document-candidate:write` | HTTP 200 with operation ID, Draft version ID, Published base version ID, confidence band, and Needs Attention |
| GET `/internal/v1/document-candidates/{operationId}` | `workload:s03`, `document-candidate:read` | HTTP 200 for the scoped receipt, or HTTP 404 when no receipt is visible |
| POST `/internal/v1/source/validate` | `workload:s04`, `source:candidate-validate` for C4 | S02 checks tracked ref, head, repositories, binding revision, policy revision, target generation, and both official automation flags |

S03 attests the typed S05 result from the authenticated internal call. S04
independently verifies workload scope, source authority, deadline, policy,
current Published version/content hash, and the full referenced section.
The content patch must reproduce the literal replacements justified by
grounded claims. S04's single transaction commits the version, full content,
mapping, evidence, audit, and receipt. Both the DB and each retry preserve
the original Published base. The source proof is current when S02 issues
it and must remain unexpired through S04 commit. The usual source guards
still revalidate at Submit, Staff Review, Manager Approval, and Publish.

The first AI revision carries `AI_GENERATED`, `AI_EXECUTION`, and the
execution reference, with no initiating human for automatic work. Human
contributor tracking continues through actual edits. API-078/081 expose
the AI workflow state, verdict, confidence band, and scoped Draft ID. The
PR path only exposes preview. Official MEDIUM proposals carry Needs Attention.

API-163 remains a candidate because this workflow reuses the existing
governance source guards and C4 readback. GitHub Check Runs require their
own non-required, exact-head acceptance. LIV-131 owns the DocumentPublished
outbox and drift reconciliation. LIV-132 owns full multi-actor UI acceptance.

## Local startup and troubleshooting

`S03_AI_ENABLED` is opt-in. Set `S03_S05_BASE_URL` to the verified S05
service origin and keep the existing C2 trust setup. For the authorized
local Compose runtime use `http://ai-service:8000` with the C2 local HTTP
opt-in. Keep S05 indexing and execution enabled with the previously
verified model digests. Use S03 V4 and S04 V17; back up the existing
databases before rollout. Existing applied migrations and S05 indexed
data are retained.

In the mounted S01 workload registry, append `document-candidate:write`
and `document-candidate:read` to s03, and `source:candidate-validate` to
s04. Preserve credentials, tenant allowlists, and all existing audiences
and operations. Recreate S01 after changing the registry. S03 and S04 use
their existing workload secret mounts.

For a real delivery correlate S02 receipt and outbox, Kafka offset, S03
analysis job and AI state, S05 execution, and S04 receipt. When C3 status
is unavailable, the worker reschedules within its deadline. When C4's
response is lost, receipt lookup reconciles a prior commit. Use a new
real GitHub occurrence only when the original evidence is superseded or
the fixture requires a new source change. Use the Newman collection
`tests/postman/liv130-controlled-draft.postman_collection.json` for
readback after the event. The `Real positive readback` folder requires an
actual job ID and SHA, plus a Draft version ID for the tracked case.
