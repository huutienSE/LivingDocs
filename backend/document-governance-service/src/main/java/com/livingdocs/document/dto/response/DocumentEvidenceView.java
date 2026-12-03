package com.livingdocs.document.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties = {"versionId", "sourceBinding", "evidence", "page", "size", "totalElements"})
public class DocumentEvidenceView {
    private final UUID versionId;
    @Schema(nullable = true)
    private final ReviewResponse.SourceBinding sourceBinding;
    private final List<ReviewContextView.Evidence> evidence;
    @Schema(minimum = "0")
    private final int page;
    @Schema(minimum = "1", maximum = "100")
    private final int size;
    @Schema(minimum = "0")
    private final long totalElements;
}
