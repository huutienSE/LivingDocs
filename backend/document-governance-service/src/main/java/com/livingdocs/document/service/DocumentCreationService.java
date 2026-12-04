package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.DocumentCreateRequest;
import com.livingdocs.document.dto.response.DocumentCreatedResponse;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

/** Use case boundary for API-100 canonical document creation. */
public interface DocumentCreationService {
    DocumentCreatedResponse createDocument(
            UUID workspaceId, String idempotencyKey, DocumentCreateRequest request, Jwt jwt, String correlationId);
}
