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

    @NotNull @Schema(example = "33333333-3333-4333-8333-333333333333") private java.util.UUID repositoryConnectionId;
    @NotNull @Schema(example = "TRACKED_BRANCH") private SourceTargetKind targetKind;
    @NotBlank @Size(max = 512) @Schema(example = "refs/heads/main") private String targetRef;
    @NotBlank @Pattern(regexp = "(?!0{40}$)[0-9a-fA-F]{40}") @Schema(example = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa") private String headSha;
    @NotBlank @Pattern(regexp = "(?!0{40}$)[0-9a-fA-F]{40}") @Schema(example = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb") private String baseSha;
    @NotNull @Schema(example = "MANIFEST") private Mode mode;
    @Min(0) @Schema(example = "0") private int page;
    @Min(1) @Max(100) @Schema(example = "50") private int size = 50;
    @Size(max = 1024) @Schema(example = "src/main/java/com/example/OrderService.java") private String beforePath;
    @Size(max = 1024) @Schema(example = "src/main/java/com/example/OrderService.java") private String afterPath;
    @NotNull @Min(1) private Long targetGeneration;
    @NotBlank @Size(max = 255) private String configRevision;
    @NotBlank @Pattern(regexp = "[0-9a-f]{64}") private String snapshotFingerprint;
    @Pattern(regexp = "(?!0{40}$)[0-9a-fA-F]{40}") private String beforeBlobSha;
    @Pattern(regexp = "(?!0{40}$)[0-9a-fA-F]{40}") private String afterBlobSha;
}
