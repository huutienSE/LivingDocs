package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Single commit detail and bounded file diff returned by API-055 when sha is specified. */
public record CommitDetailView(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID repositoryConnectionId,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String sha,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String shortSha,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String messageHeadline,
        @Schema(nullable = true) String authorName,
        @Schema(nullable = true) String authorLogin,
        @Schema(nullable = true) Instant committedAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<String> parentShas,
        int additions,
        int deletions,
        int totalFiles,
        boolean filesTruncated,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<SourceDiffFileView> files) {
    public CommitDetailView {
        parentShas = parentShas == null ? List.of() : List.copyOf(parentShas);
        files = files == null ? List.of() : List.copyOf(files);
    }
}
