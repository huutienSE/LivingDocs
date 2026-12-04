package com.livingdocs.document.dto.request;

import jakarta.validation.constraints.*;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

@Getter @Setter
public class DocumentVersionsQuery {
    @Min(0) @Schema(defaultValue = "0", minimum = "0") private int page;
    @Min(1) @Max(100) @Schema(defaultValue = "20", minimum = "1", maximum = "100") private int size = 20;
}
