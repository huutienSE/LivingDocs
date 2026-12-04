package com.livingdocs.document.model;

import com.livingdocs.document.exception.*;

import java.time.Instant;
import java.util.UUID;

/** Internal S04 validation context from a trusted source adapter, never from a browser or JWT. */
public record SourceReviewValidation(String validationId, UUID tenantId, UUID workspaceId,
                                    UUID versionId, long versionRevision, UUID repositoryConnectionId,
                                    String validatedHeadSha, Instant checkedAt, Instant expiresAt,
                                    String targetKind, String targetRef, String configRevision, String sourceRevision) {
    public SourceReviewValidation(String validationId, UUID tenantId, UUID workspaceId, UUID versionId,
                                  long versionRevision, UUID repositoryConnectionId, String validatedHeadSha,
                                  Instant checkedAt, Instant expiresAt) {
        this(validationId, tenantId, workspaceId, versionId, versionRevision, repositoryConnectionId,
                validatedHeadSha, checkedAt, expiresAt, null, null, null, null);
    }
    public void requireMatches(DocumentVersion version, Instant now) {
        if (validationId == null || validationId.isBlank() || validatedHeadSha == null || validatedHeadSha.isBlank()
                || !version.tenantId().equals(tenantId) || !version.workspaceId().equals(workspaceId)
                || !version.id().equals(versionId) || version.revision() != versionRevision
                || !version.repositoryConnectionId().equals(repositoryConnectionId)
                || checkedAt == null || checkedAt.isAfter(now) || expiresAt == null || !expiresAt.isAfter(now)
                || !expiresAt.isAfter(checkedAt)) {
            throw unavailable();
        }
        if (!version.sourceSha().equalsIgnoreCase(validatedHeadSha)) {
            throw new SourceChangedException();
        }
        if (targetKind != null && (!targetKind.equals(version.sourceTargetKind())
                || !java.util.Objects.equals(targetRef, version.sourceTargetRef())
                || !java.util.Objects.equals(configRevision, version.sourceConfigRevision()))) throw unavailable();
    }

    public static SourceValidationUnavailableException unavailable() {
        return new SourceValidationUnavailableException();
    }
}
