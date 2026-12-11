package com.livingdocs.document.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter @Setter @NoArgsConstructor
public class SourceLinkLookupRequest {
    @NotNull @Schema(example = "11111111-1111-4111-8111-111111111111") private UUID tenantId;
    @NotNull @Schema(example = "22222222-2222-4222-8222-222222222222") private UUID workspaceId;
    @NotNull @Schema(example = "33333333-3333-4333-8333-333333333333") private UUID repositoryConnectionId;
    @NotNull @Size(max = 100) @Schema(description = "One path batch; an empty batch checks version coverage without matching paths.", example = "[\"src/main/java/com/example/OrderService.java\"]")
    private List<@NotBlank @Size(max = 1024) String> changedPaths;
    @Size(max = 255) @Schema(example = "OrderService") private String symbol;
    @Min(0) @Schema(example = "0") private int page;
    @Min(1) @Max(100) @Schema(example = "50") private int size = 50;
}
