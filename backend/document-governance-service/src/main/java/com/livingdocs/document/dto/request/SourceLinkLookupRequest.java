package com.livingdocs.document.dto.request;

import jakarta.validation.constraints.*;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter @Setter @NoArgsConstructor
public class SourceLinkLookupRequest {
    @NotNull private UUID tenantId;
    @NotNull private UUID workspaceId;
    @NotNull private UUID repositoryConnectionId;
    @NotEmpty @Size(max = 100) private List<@NotBlank @Size(max = 1024) String> changedPaths;
    @Size(max = 255) private String symbol;
    @Min(0) private int page;
    @Min(1) @Max(100) private int size = 50;
}
