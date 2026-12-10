package com.livingdocs.document.dto.response;

import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.ReviewStage;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.Getter;

@Getter
@Setter
@NoArgsConstructor
@Schema(requiredProperties = {"documentId", "versionId", "state", "reviewStage", "revision", "sourceBinding", "publishedAt"})
public final class PublishedDocumentVersionView {
    private UUID documentId;
    private UUID versionId;
    @Schema(allowableValues = "PUBLISHED")
    private DocumentState state;
    @Schema(nullable = true)
    private ReviewStage reviewStage;
    @Schema(minimum = "0")
    private long revision;
    private ReviewResponse.SourceBinding sourceBinding;
    private Instant publishedAt;
}
