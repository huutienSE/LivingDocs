package com.livingdocs.dto.response;

import com.livingdocs.dto.request.SourceTargetKind;
import com.livingdocs.dto.SourceWirePatterns;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;
import lombok.Getter;

@Getter
@Schema(requiredProperties = {"tenantId", "workspaceId", "repositoryConnectionId", "targetKind", "targetRef", "resolvedSha", "configRevision", "sourceRevision", "targetGeneration", "sourceRepositoryId"})
public class SourceSnapshotView {
    @Schema(pattern = SourceWirePatterns.UUID) private final UUID tenantId;
    @Schema(pattern = SourceWirePatterns.UUID) private final UUID workspaceId;
    @Schema(pattern = SourceWirePatterns.UUID) private final UUID repositoryConnectionId;
    private final SourceTargetKind targetKind;
    @Schema(minLength = 1, maxLength = 512) private final String targetRef;
    @Schema(pattern = SourceWirePatterns.SHA) private final String resolvedSha;
    @Schema(minLength = 1, maxLength = 255, pattern = "\\S") private final String configRevision;
    @Schema(pattern = "^[1-9][0-9]*$", example = "1") private final String sourceRevision;
    @Schema(minimum = "1", example = "1") private final Long targetGeneration;
    @Schema(pattern = "^[1-9][0-9]*$", example = "123456789") private final String sourceRepositoryId;
    @Schema(nullable = true, example = "refs/heads/main") private final String baseRef;
    @Schema(nullable = true, pattern = "^[0-9a-f]{40}$", example = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb") private final String baseSha;

    public SourceSnapshotView(UUID tenantId, UUID workspaceId, UUID repositoryConnectionId, SourceTargetKind targetKind,
                              String targetRef, String resolvedSha, String configRevision,
                              String sourceRevision, Long targetGeneration, String sourceRepositoryId,
                              String baseRef, String baseSha) {
        this.tenantId = tenantId;
        this.workspaceId = workspaceId;
        this.repositoryConnectionId = repositoryConnectionId;
        this.targetKind = targetKind;
        this.targetRef = targetRef;
        this.resolvedSha = resolvedSha;
        this.configRevision = configRevision;
        this.sourceRevision = sourceRevision;
        this.targetGeneration = targetGeneration;
        this.sourceRepositoryId = sourceRepositoryId;
        this.baseRef = baseRef;
        this.baseSha = baseSha;
    }
}
