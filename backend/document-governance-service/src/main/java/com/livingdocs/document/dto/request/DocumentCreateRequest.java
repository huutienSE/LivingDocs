package com.livingdocs.document.dto.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.livingdocs.document.exception.DocumentCreationException;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import lombok.Getter;
import tools.jackson.databind.JsonNode;

/** Strict API-100 request DTO for creating a canonical document. */
@Getter
@JsonIgnoreProperties(ignoreUnknown = false)
@Schema(
        name = "DocumentCreateRequest",
        additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties = {"title", "collectionId", "repositoryConnectionId"})
public final class DocumentCreateRequest {
    public static final int MAX_TITLE_CODE_POINTS = 500;

    @NotNull
    @Schema(
            minLength = 1,
            description = "Single-line document title; must contain 1 to 500 Unicode characters after trimming leading and trailing whitespace. Control characters and line breaks are rejected.")
    private final String title;

    @NotNull
    @Schema(format = "uuid", description = "Target active collection UUID within the path workspace.")
    private final UUID collectionId;

    @NotNull
    @Schema(format = "uuid", description = "Repository connection UUID bound to the document.")
    private final UUID repositoryConnectionId;

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public DocumentCreateRequest(
            @JsonProperty("title") JsonNode titleNode,
            @JsonProperty("collectionId") JsonNode collectionIdNode,
            @JsonProperty("repositoryConnectionId") JsonNode repositoryConnectionIdNode) {
        this.title = normalizeTitle(requireString(titleNode, "title"));
        this.collectionId = parseUuid(requireString(collectionIdNode, "collectionId"), "collectionId");
        this.repositoryConnectionId =
                parseUuid(requireString(repositoryConnectionIdNode, "repositoryConnectionId"), "repositoryConnectionId");
    }

    public DocumentCreateRequest(String title, UUID collectionId, UUID repositoryConnectionId) {
        this.title = title;
        this.collectionId = collectionId;
        this.repositoryConnectionId = repositoryConnectionId;
    }

    @JsonAnySetter
    public void rejectUnknownProperty(String name, Object value) {
        throw DocumentCreationException.invalidRequest("Unknown request field is not allowed.");
    }

    /** Validates single-line title constraints on raw input, trims edges, and checks 1..500 code points. */
    public static String normalizeTitle(String rawTitle) {
        if (rawTitle == null) {
            throw DocumentCreationException.invalidRequest("Request field 'title' is required.");
        }
        rawTitle.codePoints().forEach(cp -> {
            if (cp == '\r' || cp == '\n' || cp == '\t' || Character.isISOControl(cp) || cp == 0x2028 || cp == 0x2029) {
                throw DocumentCreationException.invalidRequest(
                        "Request field 'title' must be a single line without control characters.");
            }
        });
        String stripped = rawTitle.strip();
        int codePoints = stripped.codePointCount(0, stripped.length());
        if (codePoints < 1 || codePoints > MAX_TITLE_CODE_POINTS) {
            throw DocumentCreationException.invalidRequest(
                    "Request field 'title' must contain between 1 and 500 Unicode characters after trimming.");
        }
        return stripped;
    }

    private static String requireString(JsonNode node, String fieldName) {
        if (node == null || node.isNull()) {
            throw DocumentCreationException.invalidRequest("Request field '" + fieldName + "' is required.");
        }
        if (!node.isString()) {
            throw DocumentCreationException.invalidRequest("Request field '" + fieldName + "' must be a string.");
        }
        return node.asString();
    }

    private static UUID parseUuid(String raw, String fieldName) {
        try {
            UUID parsed = UUID.fromString(raw);
            if (!parsed.toString().equalsIgnoreCase(raw)) {
                throw DocumentCreationException.invalidRequest("Request field '" + fieldName + "' must be a valid UUID.");
            }
            return parsed;
        } catch (IllegalArgumentException ex) {
            throw DocumentCreationException.invalidRequest("Request field '" + fieldName + "' must be a valid UUID.");
        }
    }
}
