package com.livingdocs.document.dto.response;

import com.livingdocs.document.model.DocumentState;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties = {"versionId", "documentId", "versionNo", "state", "revision", "sourceSha", "createdAt"})
public class DocumentDraftCreatedResponse {
    private UUID versionId;
    private UUID documentId;
    private int versionNo;
    @Schema(allowableValues = {"DRAFT"})
    private DocumentState state;
    private long revision;
    private String sourceSha;
    private Instant createdAt;
}
