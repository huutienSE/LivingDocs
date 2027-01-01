# Core test strategy

[Testing guide](../testing.md) · [Case design](test-design.md) · [Evidence index](../evidence.md)

The Core release depends on a document remaining attributable to the right repository, actors and source revision through review, publication and drift reconciliation. A test should make the failure observable at the layer that owns the decision. A successful HTTP response alone cannot establish that an event was durably admitted, a user had authority or a drift was resolved.

## Scope and test basis

The design baseline is `cd093f2351a2f13721457fb5305614fa6bd8ef6c`. Record a separate candidate revision for every execution. Reconcile the approved business rule, [OpenAPI operation](../../contracts/openapi/), [event schema](../../contracts/events/), handler and configured limit before choosing an expected outcome. Escalate discrepancies with both references. Preserve the approved rule until the discrepancy is resolved.

| Surface in the [function inventory](../../tests/design/core-functions.csv) | Operations | Verification route |
| --- | ---: | --- |
| Gateway | 101 | Real client request, Gateway policy, service decision and scoped readback |
| Internal | 17 | Workload identity, intended audience, purpose, scope and idempotency |
| Service only and provider aliases | 5 | Dedicated service or provider fixture with explicit trust boundary |
| Reserved and private contract only | 34 | Track gaps, verify exposure policy and avoid synthetic success expectations |
| Operational | 1 | Readiness and health evidence separate from user capabilities |

The inventory records candidate requirement links and raw route matches from the ten domain collections. Validate each link against the requirement text and the assertion before adding it to the requirements traceability matrix (RTM). Keep unlinked operations and requirements open. Repeated setup calls and a matching path have no independent coverage value.

## Risk and responsibility

Prioritize by the harm a failure can cause. Start with P0 operations and denied decisions. Run P1 contract and usability checks on affected features. Rows marked Review need disposition before inclusion in a release claim.

| Area | Technique and control | Required observation |
| --- | --- | --- |
| Gateway and S01 | Authentication, role and scope decision tables. Vary token, audience, subject, active membership and repository binding separately. | Reject missing authority, cross-tenant reads, stale grants and self-verification. A pending grant confers no access. Check the subject and actor in audit. |
| S02 | Provider contract, equivalence partitions, input limits, stale revision, signature and replay | Compare the complete tracked ref set and revision before and after the update. A conflict preserves server state. Duplicate delivery has one effect. |
| S03 and Kafka | Pinned snapshot comparison, duplicate and reordered events, failure and recovery | Check production and test files separately. Trace inbox, durable job and offset. Recover a blocked partition without loss or duplicate work. Unrelated FILE or METHOD evidence cannot close a drift. |
| S04 | Decision tables, state transitions, race and retry tests, response and persistence checks | Confirm independent actors, revision, version ID and content hash. Check denied transitions for unchanged state and absence of publication. |
| S05 | Data access gates, retrieval isolation, valid and invalid structured output, repeatable model evaluation | Record prompt version, model digest, pinned evidence, citations, abstentions and timing. Reject stale or unsupported edits. Score a reviewed set separately from the demo. |
| Browser and clients | Role-specific journeys, form validation, session refresh, stale conflict recovery | Compare rendered inputs with the outbound DTO and scoped readback. Verify template structure, tracked branches and error recovery. |
| Storage and operations | PostgreSQL RLS and pooled reuse, restore, migration compatibility, image rollback, readiness and alert recovery | Compare fixture checksums, allowed schema versions, per-instance observations and alert delivery. A single-node replica test covers process failure only. |

QA maintains case IDs, coverage gaps and the run ledger. Service maintainers own the rule, regression and diagnostic evidence. Operations verifies isolation, observability and rollback. The Owner decides scope changes, residual risk and release acceptance.

## Choose the technique before counting tests

1. Partition actor, resource, state and representation. Start with a valid control and isolate one invalid condition per test. Verify error precedence separately when conditions interact.
2. Derive ordered boundaries only for a measured domain with a documented rule. Use the [input inventory](../../tests/design/core-inputs.csv) to identify lengths, sizes, counts, byte limits and numeric ranges. Keep malformed input distinct from out-of-range input.
3. For dependent inputs, apply a decision table. Exercise each permitted and prohibited transition, including retries and changes of authority. Use pairwise selection for lower-risk combinations after mandatory decisions are covered.
4. Select the minimum layer that can prove each claim. Use component tests for parsing and overflow, service integration for authorization and durable state, Gateway tests for the public contract and a browser for rendered behavior. Retain real provider, Kafka and inference evidence where required.

The [35 decision groups](../../tests/design/decision-flows.csv) are scenario families. Split a row with multiple conditions into independent trials under its original ID, for example `FLOW-03/cross-tenant` and `FLOW-03/inactive`. Report the group as partial while any required branch lacks evidence.

## Acceptance journeys

| Journey | Required sequence and identity checks | Negative control |
| --- | --- | --- |
| Golden Flow 1 | Developer creates a mapped version and submits it. Staff reviews, an independent eligible Manager approves, then an authorized actor publishes. Correlate UI, API, database and audit on the same version. | No eligible Manager leaves the version pending. Restore eligibility through the approved lifecycle and verify continuity of version ID and content hash. Reject self-approval and stale publication. |
| Golden Flow 2 | Signed PR preview stays read-only. A tracked push creates a durable job. Pinned analysis and grounded inference produce a proposal. Human approval and publication emit DocumentPublished. Verify RESOLVED on the same mapped drift. | Deny duplicate or stale input and mismatched coverage. A preview cannot create an Official Draft. A different publication cannot resolve the target. |

Keep accepted historical runs with their original scope. For each candidate, compare affected paths and configuration, run relevant regression and smoke checks, and identify which claims still depend on historical evidence. Combine events only when correlation and chronology prove one continuous run.

## Execution gates

| Gate | Entry | Exit |
| --- | --- | --- |
| Design | Reviewed requirement and applicable scope | Stable input rules, controls, expected results, assertions and explicit gaps |
| Offline CI | Checkout and pinned job toolchain | Existing selections remain intact. Trace, mutation, CLI safety and script checks pass. |
| Integration | Authorized disposable state, known roles, exact revision and observable dependencies | Test totals, skips, assertions and readbacks reconciled. No unexpected side effects. |
| Release review | Candidate images, configuration and evidence references identified | All applicable P0 conditions have evidence or an explicit Owner disposition. Escalate unresolved isolation, authorization, durability and integrity failures. Record remaining risks and rerun affected checks after fixes. |

Run the applicable commands in the [testing guide](../testing.md). Never use the shared demo to reset fixtures or reproduce destructive failures. Keep load, external delivery and real model evaluation opt-in.

## Evidence, defects and retests

Keep private run records outside the repository. Join the following records by stable IDs and retain earlier attempts.

| Record | Minimum fields |
| --- | --- |
| Trace | Requirement and revision, operation, case ID, technique, tags, assertion ID and scope |
| Attempt | Run ID, UTC time, candidate SHA, suite revision, fixture fingerprint, role, profile, expected and actual result, reached condition, outcome and sanitized evidence reference |
| Defect | Finding or issue ID, failing attempt, impact, affected rule, owner, disposition and fix SHA |
| Retest | New run ID, original failure, fix SHA, unchanged control or documented differences, outcome and related regression |

Use PASS or FAIL for evaluated claims. Use BLOCKED for unmet prerequisites or masked targets, SKIPPED for deliberate omissions with reasons, NOT RUN for no attempt and UNKNOWN for unavailable evidence. Use PARTIAL for incomplete groups. A retry never erases the first failure. Keep tokens, provider payloads, user data and raw Newman reports out of artifacts. Report latency with sample size, input profile, cold or warm state and measured interval.

### Batch evidence and defect triage

The [full collection runner](test-design.md#report-and-retest) records outcomes by case and assertion ID. Reconcile the selected population against the run, including cases missing from a Desktop export. Keep the original JSON and create a new directory for each attempt. Use the workbook for triage. Distinguish fixture failure, transport failure, contract mismatch and reproducible product defect. Assign an issue and fix revision only after confirming the failing invariant.

Batch writes vary collision keys to allow a single disposable environment. Track their results separately from strict OVAT evidence. Reproduce an ambiguous failure with the original companion fields and equivalent state. After a fix, run the affected cases with their controls, then the relevant regression suite. A partial retest cannot replace a complete run. The Owner reviews unresolved failures, missing evidence and release impact.
