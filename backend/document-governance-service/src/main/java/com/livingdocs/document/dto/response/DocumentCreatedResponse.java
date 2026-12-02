package com.livingdocs.document.dto.response;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;
import lombok.Getter;

/** Canonical response payload for API-100 document creation (201 Created and exact replay). */
@Getter
@JsonPropertyOrder({"documentId", "workspaceId", "collectionId", "repositoryConnectionId", "title", "ownershipRef", "status"})
@Schema(
        name = "DocumentCreatedResponse",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties = {
                "documentId",
                "workspaceId",
                "collectionId",
                "repositoryConnectionId",
                "title",
                "ownershipRef",
                "status"
        })
public final class DocumentCreatedResponse {
    @Schema(format = "uuid") private final UUID documentId;
    @Schema(format = "uuid") private final UUID workspaceId;
    @Schema(format = "uuid") private final UUID collectionId;
    @Schema(format = "uuid") private final UUID repositoryConnectionId;
    @Schema(minLength = 1, maxLength = 500) private final String title;
    @Schema(format = "uuid") private final String ownershipRef;
    @Schema(allowableValues = {"ACTIVE"}) private final String status;

    @JsonCreator
    public DocumentCreatedResponse(
            @JsonProperty("documentId") UUID documentId,
            @JsonProperty("workspaceId") UUID workspaceId,
            @JsonProperty("collectionId") UUID collectionId,
            @JsonProperty("repositoryConnectionId") UUID repositoryConnectionId,
            @JsonProperty("title") String title,
            @JsonProperty("ownershipRef") String ownershipRef,
            @JsonProperty("status") String status) {
        this.documentId = documentId;
        this.workspaceId = workspaceId;
        this.collectionId = collectionId;
        this.repositoryConnectionId = repositoryConnectionId;
        this.title = title;
        this.ownershipRef = ownershipRef;
        this.status = status;
    }
}
