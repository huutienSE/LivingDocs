package com.livingdocs.document.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter @Setter @NoArgsConstructor
public class DocumentSourceLinksRequest {
    public enum Completeness { COMPLETE, UNMAPPED, INCOMPLETE }
    @NotNull private UUID documentVersionId;
    @NotNull private Completeness completeness;
    @NotNull @Size(max = 100) @Schema(description = "Replace links only for the exact Draft version. UNMAPPED explicitly assesses an empty mapping; missing assessment remains INCOMPLETE.")
    private List<@Valid Link> links;

    @Getter @Setter @NoArgsConstructor
    public static class Link {
        @NotNull @Schema(example = "55555555-5555-4555-8555-555555555555") private UUID documentVersionId;
        @NotBlank @Size(max = 1024) @Schema(example = "src/main/java/com/example/OrderService.java") private String sourcePath;
        @Size(max = 255) @Schema(example = "OrderService") private String symbol;
        @Size(max = 255) @Schema(example = "overview") private String sectionRef;
    }
}
