package com.livingdocs.document.service;

import com.livingdocs.document.dto.response.PublishedDocumentVersionView;
import com.livingdocs.document.dto.response.SuccessResponse;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

public interface DocumentPublishService {
    Outcome publish(UUID versionId, long expectedRevision, String key, Jwt jwt, String correlation);

    sealed interface Outcome permits Published, RevalidationRequired {}
    record Published(SuccessResponse<PublishedDocumentVersionView> response, String etag) implements Outcome {}
    record RevalidationRequired(UUID occurrenceId, String correlationId, String detail) implements Outcome {}
}
