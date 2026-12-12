package com.livingdocs.document.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import java.util.List;
import java.util.UUID;

@Getter @Setter @NoArgsConstructor
public class DocumentContextRequest {
    @Valid @NotNull private Scope scope;
    @NotNull private View view;
    @NotNull @Size(min = 1, max = 10) private List<@NotNull UUID> documentIds;
    @Schema(description = "Required only for the CONTENT view of one document.")
    private UUID documentVersionId;

    public enum View { METADATA, CONTENT }

    @Getter @Setter @NoArgsConstructor
    public static class Scope {
        @NotNull private UUID tenantId;
        @NotNull private UUID workspaceId;
        @NotNull private UUID repositoryConnectionId;
    }
}
