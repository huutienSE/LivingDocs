package com.livingdocs.document.dto.request;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.model.ContentFormat;
import com.livingdocs.document.model.DraftSourceRelationship;
import com.livingdocs.document.model.DraftSourceTargetKind;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import lombok.Getter;
import tools.jackson.databind.JsonNode;

@Getter
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties = {"content", "targetKind", "targetRef", "sourceRelationship"})
public final class DocumentDraftRequest {
    public static final int MAX_CONTENT_BYTES = 256 * 1024;

    @NotBlank
    @Schema(description = "Non-blank initial content, stored verbatim. Maximum 262144 UTF-8 bytes.")
    private final String content;
    @Schema(defaultValue = "MARKDOWN", nullable = true)
    private final ContentFormat contentFormat;
    @Schema(nullable = true)
    private final UUID templateVersionId;
    @NotNull
    private final DraftSourceTargetKind targetKind;
    @NotBlank
    @Schema(maxLength = 255, description = "Full refs/heads/ branch ref or decimal PR number.")
    private final String targetRef;
    @Schema(nullable = true, pattern = "^[0-9a-fA-F]{40}$",
            description = "Optional non-zero SHA assertion against the current target head.")
    private final String explicitSha;
    @NotNull
    private final DraftSourceRelationship sourceRelationship;

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public DocumentDraftRequest(
            @JsonProperty("content") JsonNode content,
            @JsonProperty("contentFormat") JsonNode contentFormat,
            @JsonProperty("templateVersionId") JsonNode templateVersionId,
            @JsonProperty("targetKind") JsonNode targetKind,
            @JsonProperty("targetRef") JsonNode targetRef,
            @JsonProperty("explicitSha") JsonNode explicitSha,
            @JsonProperty("sourceRelationship") JsonNode sourceRelationship) {
        this.content = text(content, "content");
        String format = text(contentFormat, "contentFormat");
        this.contentFormat = format == null ? ContentFormat.MARKDOWN : parseEnum(ContentFormat.class, format);
        String template = text(templateVersionId, "templateVersionId");
        this.templateVersionId = template == null ? null : parseUuid(template);
        this.targetKind = parseEnum(DraftSourceTargetKind.class, text(targetKind, "targetKind"));
        this.targetRef = text(targetRef, "targetRef");
        String sha = text(explicitSha, "explicitSha");
        this.explicitSha = sha == null ? null : sha.toLowerCase(Locale.ROOT);
        this.sourceRelationship = parseEnum(DraftSourceRelationship.class, text(sourceRelationship, "sourceRelationship"));

        validateContent(this.content);
        if (!this.targetKind.accepts(this.targetRef) || !StandardCharsets.UTF_8.newEncoder().canEncode(this.targetRef)) {
            throw invalid("Target reference is invalid for the selected target kind.");
        }
        if (sha != null && !isCommitSha(sha)) {
            throw invalid("Explicit SHA must be a non-zero 40-digit hexadecimal commit SHA.");
        }
    }

    static void validateContent(String content) {
        if (content == null || content.codePoints().allMatch(cp ->
                Character.isWhitespace(cp) || Character.isSpaceChar(cp))
                || content.indexOf(0) >= 0 || !StandardCharsets.UTF_8.newEncoder().canEncode(content)
                || content.getBytes(StandardCharsets.UTF_8).length > MAX_CONTENT_BYTES) {
            throw invalid("Content must be non-blank valid UTF-8 text of at most 262144 bytes.");
        }
    }

    public static boolean isCommitSha(String sha) {
        return sha != null && sha.matches("[0-9a-fA-F]{40}") && !sha.equals("0".repeat(40));
    }

    @JsonAnySetter
    public void rejectUnknownProperty(String name, JsonNode value) {
        throw invalid("Unknown request field is not allowed.");
    }

    static String text(JsonNode node, String field) {
        if (node == null || node.isNull()) return null;
        if (!node.isString()) throw invalid("Request field '" + field + "' must be a string.");
        return node.asString();
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value) {
        if (value != null) {
            try {
                return Enum.valueOf(type, value);
            } catch (IllegalArgumentException ignored) {
                // Convert invalid enum values to the API's structured validation response.
            }
        }
        throw invalid("Missing or invalid " + type.getSimpleName() + " value.");
    }

    private static UUID parseUuid(String text) {
        try {
            UUID id = UUID.fromString(text);
            if (id.toString().equalsIgnoreCase(text)) return id;
        } catch (IllegalArgumentException ignored) {
            // Shortened UUIDs and non-UUID text both fail the same contract.
        }
        throw invalid("Template version must be a valid UUID.");
    }

    private static ReviewRequestException invalid(String message) {
        return new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, message);
    }
}
