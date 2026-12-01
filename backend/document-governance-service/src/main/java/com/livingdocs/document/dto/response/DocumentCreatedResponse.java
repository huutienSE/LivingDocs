package com.livingdocs.document.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/** Canonical response payload for API-100 document creation (201 Created and exact replay). */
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
public record DocumentCreatedResponse(
        @Schema(format = "uuid") UUID documentId,
        @Schema(format = "uuid") UUID workspaceId,
        @Schema(format = "uuid") UUID collectionId,
        @Schema(format = "uuid") UUID repositoryConnectionId,
        @Schema(minLength = 1, maxLength = 500) String title,
        @Schema(format = "uuid") String ownershipRef,
        @Schema(allowableValues = {"ACTIVE"}) String status) {}
