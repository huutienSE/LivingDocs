package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

/** Diff entry for a changed source file in API-054 and API-055. */
public record SourceDiffFileView(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String path,
        @Schema(nullable = true) String previousPath,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String status,
        int additions,
        int deletions,
        @Schema(nullable = true) String blobSha,
        @Schema(nullable = true) String patch,
        boolean patchTruncated) {}
