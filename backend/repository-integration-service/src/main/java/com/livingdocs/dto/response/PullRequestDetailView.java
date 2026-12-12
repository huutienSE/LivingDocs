package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Pull request detail with bounded file diffs returned by API-054. */
public record PullRequestDetailView(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID repositoryConnectionId,
        int number,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String state,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String headRef,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String headSha,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String baseRef,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String baseSha,
        @Schema(nullable = true) String authorLogin,
        @Schema(nullable = true) Instant updatedAt,
        boolean draft,
        int additions,
        int deletions,
        int changedFiles,
        boolean filesTruncated,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) List<SourceDiffFileView> files) {
    public PullRequestDetailView {
        files = files == null ? List.of() : List.copyOf(files);
    }
}
