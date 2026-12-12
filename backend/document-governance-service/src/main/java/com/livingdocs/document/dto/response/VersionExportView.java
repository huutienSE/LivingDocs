package com.livingdocs.document.dto.response;

import com.livingdocs.document.entity.VersionExportEntity;
import java.time.Instant;
import java.util.UUID;

public record VersionExportView(
        UUID exportId,
        UUID documentVersionId,
        UUID repositoryConnectionId,
        String targetBranch,
        String status,
        Instant createdAt) {

    public static VersionExportView from(VersionExportEntity entity) {
        return new VersionExportView(entity.getId(), entity.getDocumentVersionId(),
                entity.getRepositoryConnectionId(), entity.getTargetBranch(), entity.getStatus(),
                entity.getCreatedAt());
    }
}
