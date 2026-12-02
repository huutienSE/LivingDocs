package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.DocumentDraftRequest;
import com.livingdocs.document.dto.response.DocumentDraftCreatedResponse;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

public interface DocumentDraftService {
    DocumentDraftCreatedResponse createDraft(UUID documentId, String idempotencyKey,
            DocumentDraftRequest request, Jwt jwt, String correlationId);
}
