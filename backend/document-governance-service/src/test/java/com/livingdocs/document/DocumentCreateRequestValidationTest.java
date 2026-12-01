package com.livingdocs.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.livingdocs.document.dto.request.DocumentCreateRequest;
import com.livingdocs.document.exception.DocumentCreationErrorCode;
import com.livingdocs.document.exception.DocumentCreationException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DocumentCreateRequestValidationTest {
    private static final JsonMapper DEFAULT_MAPPER = JsonMapper.builder().build();

    @Test
    void validPayload_trimsEdgesPreservesInternalSpacesAndAccepts500CodePoints() {
        UUID collectionId = UUID.randomUUID();
        UUID repositoryId = UUID.randomUUID();
        String emojiTitle = "  " + "\uD83D\uDE80".repeat(498) + " A  B  ";
        // Notice 498 emoji + " A  B" -> stripped has 498 + 5 = 503? Let's test exact 500:
        String exact500 = "\uD83D\uDE80".repeat(495) + " A  B"; // 495 + 5 = 500 code points, >500 UTF-16 chars

        String json = """
                {
                  "title": "  Hello   LivingDocs  ",
                  "collectionId": "%s",
                  "repositoryConnectionId": "%s"
                }
                """.formatted(collectionId, repositoryId);
        DocumentCreateRequest parsed = DEFAULT_MAPPER.readValue(json, DocumentCreateRequest.class);
        assertThat(parsed.getTitle()).isEqualTo("Hello   LivingDocs");
        assertThat(parsed.getCollectionId()).isEqualTo(collectionId);
        assertThat(parsed.getRepositoryConnectionId()).isEqualTo(repositoryId);

        assertThat(DocumentCreateRequest.normalizeTitle("  x  ")).isEqualTo("x");
        assertThat(DocumentCreateRequest.normalizeTitle("  " + exact500 + "  ")).isEqualTo(exact500);
        assertThat(exact500.length()).isGreaterThan(500);
        assertThat(exact500.codePointCount(0, exact500.length())).isEqualTo(500);
        assertThat(emojiTitle).isNotBlank();
    }

    @Test
    void unknownProperties_areRejectedWithoutEchoingFieldNameInDomainException() {
        UUID collectionId = UUID.randomUUID();
        UUID repositoryId = UUID.randomUUID();
        for (String unknownField : List.of("templateId", "tenantId", "ownershipRef", "contentMarkdown", "status")) {
            String json = """
                    {
                      "title": "Valid Title",
                      "collectionId": "%s",
                      "repositoryConnectionId": "%s",
                      "%s": "%s"
                    }
                    """.formatted(collectionId, repositoryId, unknownField, UUID.randomUUID());
            assertThatThrownBy(() -> DEFAULT_MAPPER.readValue(json, DocumentCreateRequest.class))
                    .satisfies(ex -> {
                        DocumentCreationException domain = findDomainException(ex);
                        if (domain != null) {
                            assertThat(domain.getErrorCode()).isEqualTo(DocumentCreationErrorCode.INVALID_REQUEST);
                            assertThat(domain.getMessage()).doesNotContain(unknownField);
                        }
                    });
        }
    }

    @Test
    void missingNullWrongTypeOrInvalidUuid_areRejectedAsInvalidRequest() {
        UUID collectionId = UUID.randomUUID();
        UUID repositoryId = UUID.randomUUID();

        List<String> invalidPayloads = List.of(
                """
                {"collectionId":"%s","repositoryConnectionId":"%s"}
                """.formatted(collectionId, repositoryId),
                """
                {"title":null,"collectionId":"%s","repositoryConnectionId":"%s"}
                """.formatted(collectionId, repositoryId),
                """
                {"title":123,"collectionId":"%s","repositoryConnectionId":"%s"}
                """.formatted(collectionId, repositoryId),
                """
                {"title":"Valid","collectionId":true,"repositoryConnectionId":"%s"}
                """.formatted(repositoryId),
                """
                {"title":"Valid","collectionId":"not-a-uuid","repositoryConnectionId":"%s"}
                """.formatted(repositoryId),
                """
                {"title":"Valid","collectionId":"1-2-3-4-5","repositoryConnectionId":"%s"}
                """.formatted(repositoryId),
                """
                {"title":"Valid","collectionId":"%s","repositoryConnectionId":{}}
                """.formatted(collectionId),
                """
                {"title":"Valid","collectionId":"%s"}
                """.formatted(collectionId));

        for (String payload : invalidPayloads) {
            assertThatThrownBy(() -> DEFAULT_MAPPER.readValue(payload, DocumentCreateRequest.class))
                    .satisfies(ex -> assertThat(findDomainException(ex))
                            .isNotNull()
                            .extracting(DocumentCreationException::getErrorCode)
                            .isEqualTo(DocumentCreationErrorCode.INVALID_REQUEST));
        }
    }

    @Test
    void controlCharactersLineSeparatorsBlankAndOver500CodePoints_areRejected() {
        List<String> badTitles = List.of(
                "Title\nSecondLine",
                "Title\rSecondLine",
                "Title\tTabbed",
                "  \nLeadingNewline  ",
                "Null\0Byte",
                "Unit\u001FSeparator",
                "Line\u2028Sep",
                "Para\u2029Sep",
                "",
                "     ",
                "a".repeat(501),
                "\uD83D\uDE80".repeat(501));

        for (String badTitle : badTitles) {
            assertThatThrownBy(() -> DocumentCreateRequest.normalizeTitle(badTitle))
                    .isInstanceOf(DocumentCreationException.class)
                    .extracting(ex -> ((DocumentCreationException) ex).getErrorCode())
                    .isEqualTo(DocumentCreationErrorCode.INVALID_REQUEST);
        }
    }

    private static DocumentCreationException findDomainException(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof DocumentCreationException creationException) {
                return creationException;
            }
        }
        return null;
    }
}
