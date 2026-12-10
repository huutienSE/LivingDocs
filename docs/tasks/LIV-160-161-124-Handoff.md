# LIV-160 / LIV-161 / LIV-124 — local implementation handoff

## Scope and baseline

- Branch: `feature/LIV-160-161-124-tracked-branches-webhook-foundation`.
- Base: `3a4d4a4f1be9b5012cab4070bf47d3817ba3633d`, develop after PR #67.
- Six business slices have separate `(S)` commits. Test, contract and follow-up corrections are separate commits. No push, PR, merge, Jira or Confluence update.
- The pre-existing staged `docs/xay_dung_cac_api_de_hoan_thanh_flow1 (2).md` remains outside these commits.

## Implemented behavior

API-057 reads the tenant repository snapshot, evaluates S01 `TRACKED_BRANCH_READ`, then returns active exact refs, default branch and composite configuration revision. It does not discover branches or implicitly track the default branch.

API-058 evaluates `TRACKED_BRANCH_CONFIGURE`, canonicalizes exact refs in UTF-8 order, recognizes same-set no-op independently of stale revision, verifies repository/installation access and desired refs outside the transaction, then applies the replacement with CAS. The service owns a short transaction; the store requires it. GitHub row is locked before repository row. Changed configuration and append-only before/after audit commit together. Empty desired sets are verified mutations; duplicates, invalid refs, inaccessible branches and stale changed sets fail. Request deadline is checked before mutation and before the transaction returns.

V8 separates binding security revision from configuration revision. Config-only edits preserve VERIFIED grants and cannot repair a stale binding proof. Parent credential/security changes still invalidate the binding. V9 adds a transactionally allocated policy authority revision and safe platform baseline. V10 maintains a narrow provider-identity directory; returned IDs confer no authority and are rechecked in each tenant.

Policy resolution follows `Platform Guardrail > Repository Override > Workspace Default > Platform Default`. PR verification stays mandatory. Initial automation flags are OFF. A push cannot distinguish direct commits from merges, so preparation fails closed unless both applicable automation permissions allow it. PR verification classification is independent of optional PR automation.

The webhook parser verifies HMAC SHA-256 over bounded exact raw bytes before parsing. Secrets come from an external byte source/file and are not logged. The foundation uses only provider installation/repository IDs for directory lookup, rechecks bindings under tenant RLS and verifies current GitHub source. Observation version is captured before remote verification. Unsupported/stale events produce no change intent. A failure in one binding fails preparation instead of returning a completed delivery.

PR opened/synchronize/reopened produce preview proposals with exact PR head and base tip; fork source identity must match GitHub evidence. Closed/merged PRs and retargeting produce lifecycle invalidation proposals rather than official intents. Source revalidation checks PR state and identity before treating a closed PR as absent. Branch deletion is lifecycle-only. Push before/after are retained exactly; no ancestry assumption is made for force pushes.

`SourceObservationCore` requires a caller transaction. Existing API-069/070 callers retain the `JpaSourceObservationStore` REQUIRES_NEW wrapper across an explicit Spring bean boundary. `writeVerifiedWebhook(Proposal)` uses webhook proof expiry, not a fabricated JWT. Configuration checks, tenant RLS, lock order, observation CAS and authoritative generation SQL are reused.

## PR4 integration seam

1. Read a bounded request, load webhook secret outside source control, then call `VerifiedWebhookParser` and `WebhookFoundation.prepare`.
2. Treat the immutable proposals as short-lived evidence, not permission to acknowledge delivery. Canonical PR refs are exposed by `Proposal.canonicalRef()`.
3. Before admission, reverify expired source evidence outside DB locks. Open one tenant-scoped transaction and recheck active binding, binding revision, configuration revision, effective policy revision and observation version using the same lock order.
4. Call `SourceObservationCore.writeVerifiedWebhook` in that transaction. It must not be called through the REQUIRES_NEW API wrapper. Any non-ACCEPTED result aborts admission.
5. Use the returned authoritative generation for C1 occurrence identity. Persist receipt, lifecycle occurrence and immutable outbox record together with observation. On any failure, roll all of them back. `C1Identity` matches the frozen cross-language fingerprint/partition vectors; provider delivery ID is not semantic occurrence identity.
6. Only acknowledge HTTP after durable admission commits. Relay/Kafka work starts after commit. Retry must reuse the persisted immutable event.

The core alone does **not** re-evaluate S01 permissions, policy or all admission fences. PR4 owns those checks and the atomic receipt/occurrence/outbox transaction. Lifecycle deletion/recreation, recurring transitions and delivery replay need the durable occurrence ledger; this PR does not promise that every intermediate GitHub transition is observed.

API-068 is explicitly denied at direct S02 and remains blocked in Gateway. It returns a stable 503 Problem response and cannot emit a successful business ACK. No receipt/outbox/Kafka/S03 implementation is present.

## Review disposition

| Axis | Finding | Disposition |
|---|---|---|
| Spec | Empty-set mutation skipped GitHub repository verification | Fixed; access verification also runs for empty changed sets |
| Spec | UTF-16/UTF-8 ordering broke Unicode same-set no-op | Fixed; service and PostgreSQL use UTF-8 ordering |
| Spec | Closed/retargeted PR could retain current preview | Fixed; lifecycle proposals and state-aware C2 revalidation |
| Spec | Closed PR absence could bypass number/repository validation | Fixed; identity and valid state precede present/absent |
| Standards | Concrete business services, DTO records/manual mapping | Fixed; interface/implementation, constrained DTO classes, MapStruct |
| Standards | Store owned use-case transaction | Fixed; service TransactionTemplate, store MANDATORY |
| Standards | Disabled webhook lacked RFC9457; tracked Allow header wrong | Fixed; Problem writer and GET/PUT Allow |
| Local review | Late provider response could reach configuration mutation after deadline | Fixed; deadline fences before mutation and return |

Independent Standards and Spec rechecks reported no remaining findings in their reviewed scope. Full-suite failures were retained as evidence before correction: initial clean hit a locked pre-existing log; one run lacked environment credentials; DB-enabled regression exposed old binding assertions; repeating fixed-ID baseline fixtures against a reused DB caused duplicate IDs. A standard-output run completed 455 tests with zero failure/error and two live skips, then packaging hit the running service's locked JAR. The final output directory is isolated.

A subsequent shared-JVM run on the last source revision reported two 503 failures in existing real-HTTP authorization context tests. Both passed in the focused reproduction without changing assertions/timeouts. Full verification was then rerun with `-DreuseForks=false` to isolate static fixtures by test class, on a fresh PostgreSQL database; retries were not enabled. Preserve this distinction when interpreting the default shared-JVM suite's stability.

## Test map and limits

| Seam | Evidence |
|---|---|
| Public HTTP, signed human JWT, real S02 store | `RepositoryConnectionListHttpContractTests.trackedBranchPutReadsBackRealDatabaseAndAtomicAudit` |
| API-039 scoped service assertion over controlled HTTP | `S01RepositoryConnectAuthorityTests.trackedBranchAssertionsBindActionAndRepository` |
| PostgreSQL replacement/CAS/rollback/RLS | `RepositoryConnectionPersistenceTests` |
| Binding security and parent snapshot races | `RepositoryBindingIntegrationTests` |
| Exact raw HMAC, policy hierarchy, C1 Java vectors | `WebhookFoundationTests` |
| Signed routing, fanout failure, stale source, PR fork and lifecycle | `VerifiedWebhookRoutingTests` |
| Caller rollback and existing C2 behavior | `SourceObservationPersistenceTests` and existing source HTTP/service tests |
| Populated V7 → V10 upgrade | SQL migration harness under `ld_s02_migrator`/`ld_s02_app`; existing repository backfilled into directory, scoped policy assigned authority revision, existing CONNECT audit retained; `UPGRADE_V7_TO_V10_PASS` |

Final full verification on source/test revision `1eab68a`: **BUILD SUCCESS**, **456 tests / 0 failures / 0 errors / 2 live skips**; executable JAR packaged successfully. S01/GitHub dependencies are controlled test adapters in the new public HTTP readback test. GitHub live tests and real GitHub→Gateway→outbox→Kafka→S03 are not claimed. Gateway exposure is checked statically; no new Gateway runtime integration is claimed. Exact commands, report paths and artifact digest are recorded in `LIV-160-161-124.md`.

The verification-only POM is a copy of the repository POM with just `build.directory` and `build.finalName` changed. A structural XML comparison confirmed those are its only semantic changes. It is removed after verification; production build configuration is unchanged. Future runs can use the existing `livingdocs.build.directory` Maven property to choose a fresh output directory. Use a fresh isolated DB as several existing fixtures commit fixed UUID/provider IDs and cannot be rerun against retained fixture data.

### Post-review D15 and live update

The 456-test result above is the earlier `1eab68a` checkpoint. Subsequent review found CI S02 counts lagging V8–V10 and the ingress body/deadline limits incomplete. Commits `3bb3e55` and `082454c` fix these with dedicated behavior tests committed first. The internal ingress service bounds raw body/headers and uses one deadline through HMAC, parsing and proposal preparation; it does not enable API-068 or perform durable admission. `SourceResolveService` and `SourceValidationService` were not changed to make live tests pass.

The two previously skipped GitHub live cases passed against a fresh database and the configured real GitHub repository (**2/2, no skips**). The post-fix full `mvn verify` with those live cases enabled passed **462/462**, 0 failures/errors/skips, and packaged the JAR. This proves branch HEAD/SHA validation and workspace isolation, not webhook ACK or outbox delivery. A prior direct test attempt left the old disposable Docker source database at Flyway V5 after a pre-existing populated-data V6 backfill failed under FORCE RLS; the fresh test database and original volume were removed/retained respectively as detailed in the [task record](LIV-160-161-124.md). See [Test Guide](LIV-160-161-124-Test-Guide.md) for Windows/macOS replay.

## Process deviations

The initial behavior tests were committed before the six business slices. Coverage gaps found during review were addressed with additional test-only commits after implementation. Therefore the stronger execution-plan claim that **all** tests were frozen before production is not satisfied. Follow-up production fixes are separate commits instead of rewriting the local test-first history. This is an explicit deviation from the one-production-commit-per-slice plan; the six original `(S)` commits remain easy to identify.
