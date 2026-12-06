package com.livingdocs.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter @Setter @NoArgsConstructor
@Schema(name = "SourceContentRequest", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public class SourceContentHttpRequest {
    public enum Mode { MANIFEST, FILE }

    @NotNull private java.util.UUID repositoryConnectionId;
    @NotNull private SourceTargetKind targetKind;
    @NotBlank @Size(max = 512) private String targetRef;
    @NotBlank @Pattern(regexp = "(?!0{40}$)[0-9a-fA-F]{40}") private String headSha;
    @Pattern(regexp = "(?!0{40}$)[0-9a-fA-F]{40}") private String baseSha;
    @NotNull private Mode mode;
    @Min(0) private int page;
    @Min(1) @Max(100) private int size = 50;
    @Size(max = 1024) private String beforePath;
    @Size(max = 1024) private String afterPath;
}
