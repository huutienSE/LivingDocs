package com.livingdocs.document.dto.request;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class ApprovalHistoryQuery {
    @Min(0)
    @Schema(defaultValue = "0", minimum = "0")
    private int page;

    @Min(1)
    @Schema(minimum = "1", description = "Default and maximum are server-configured")
    private Integer size;
}
