package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/** Pull request summary returned by API-053. */
public record PullRequestSummaryView(
        int number,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String title,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String state,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String headRef,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String headSha,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String baseRef,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String baseSha,
        @Schema(nullable = true) String authorLogin,
        @Schema(nullable = true) Instant updatedAt,
        boolean draft) {}
