package com.livingdocs.document.client;

import com.livingdocs.document.model.DraftSourceTargetKind;
import java.util.UUID;

/** S04 port for API-069. Implementations resolve with the S04 workload for the exact authorized scope. */
public interface DocumentDraftSourceResolver {
    /** Return a verified snapshot or throw DocumentDraftException for missing target, stale SHA or unavailable source. */
    Snapshot resolve(Selection selection, String correlationId);

    record Scope(UUID tenantId, UUID workspaceId, UUID repositoryConnectionId) {}

    record Selection(Scope scope, DraftSourceTargetKind targetKind, String targetRef, String explicitSha) {}

    record Snapshot(Scope scope, DraftSourceTargetKind targetKind, String targetRef, String resolvedSha,
                    String configRevision) {}
}
