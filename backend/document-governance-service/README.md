# S04 Document Governance

S04 owns document collections, structured templates, version content, source links, review decisions, publication audit and the publication outbox. It uses the `document` schema. See the [authoring](../../contracts/openapi/s04-document.yaml) and [review](../../contracts/openapi/s04-document-review.yaml) contracts.

## Publication rules

1. A Developer creates a draft in an authorized collection. Link the relevant sections to source at the intended revision. Template creation requires a document type and structured sections.
2. Submit the current version for Staff review. Keep the current revision or strong ETag where the operation requires it. Reload on conflicts and review changes before retrying.
3. Staff review the submitted content. Staff corrections are limited to supported prose edits. A pass can wait for an eligible independent Manager without changing the submitted version.
4. The Manager approves the reviewed version and publishes. S04 rechecks scope and eligibility. Verify the version ID, content hash, audit trail and published readback together.

PR preview cannot create an official version. For an eligible tracked-branch change, S04 validates a controlled draft request from S03. The human publication rules still apply. S04 emits `DocumentPublished` and S03 checks the matching source coverage before resolving drift.

## Verification

Run `./mvnw -B -ntp clean verify` with Docker available. Check stale revisions, unauthorized and cross-workspace requests, self-approval rejection, continuity and idempotent publication. Use [manual runners](../../docs/testing.md) only with dedicated fixtures. Operational image rollback does not revert published versions.
