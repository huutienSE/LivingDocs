package com.livingdocs.document.dto.response;

import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.ReviewStage;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Getter;

@Getter
@AllArgsConstructor
@Schema(requiredProperties = {"documentId", "versionId", "state", "reviewStage", "revision", "sourceBinding", "publishedAt"})
public final class PublishedDocumentVersionView {
    private final UUID documentId;
    private final UUID versionId;
    @Schema(allowableValues = "PUBLISHED")
    private final DocumentState state;
    @Schema(nullable = true)
    private final ReviewStage reviewStage;
    @Schema(minimum = "0")
    private final long revision;
    private final ReviewResponse.SourceBinding sourceBinding;
    private final Instant publishedAt;
}
