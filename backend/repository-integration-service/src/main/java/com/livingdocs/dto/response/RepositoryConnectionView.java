package com.livingdocs.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Typed repository connection response view; never exposes credentials or tracked branches (D01, D07, D09). */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class RepositoryConnectionView {
    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private UUID repositoryConnectionId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private UUID workspaceId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private UUID githubConnectionId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private String externalRepoId;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private String repositoryFullName;

    private String defaultBranch;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private String status;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private Instant createdAt;

    @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
    private Instant updatedAt;
}
