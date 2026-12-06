package com.livingdocs.document.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter @Setter @NoArgsConstructor
public class DocumentSourceLinksRequest {
    @NotNull @Size(max = 100) private List<@Valid Link> links;

    @Getter @Setter @NoArgsConstructor
    public static class Link {
        @NotNull private UUID documentVersionId;
        @NotBlank @Size(max = 1024) private String sourcePath;
        @Size(max = 255) private String symbol;
        @Size(max = 255) private String sectionRef;
    }
}
