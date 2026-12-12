package com.livingdocs.document.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** API-128 body: target branch in the version's connected repository. */
public record VersionExportRequest(
        @NotBlank @Size(max = 255)
        @Pattern(regexp = "^[A-Za-z0-9._/-]{1,255}$") String targetBranch) {
}
