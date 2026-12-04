package com.livingdocs.document.dto.response;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import lombok.Builder;
import lombok.Getter;
@Getter @Builder
@Schema(additionalProperties=Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties={"versionId","items","page","size","totalElements"})
public class ReviewCommentList {
    private final UUID versionId;
    private final List<ReviewCommentView> items;
    @Schema(minimum="0") private final int page;
    @Schema(minimum="1") private final int size;
    @Schema(minimum="0", format="int64") private final long totalElements;
}
