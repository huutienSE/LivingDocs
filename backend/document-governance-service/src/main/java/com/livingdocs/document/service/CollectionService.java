package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.CollectionCreateRequest;
import com.livingdocs.document.dto.response.CollectionPage;
import com.livingdocs.document.dto.response.CollectionView;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

public interface CollectionService {
    CollectionPage list(UUID workspaceId, int page, int size, Jwt actor, String correlationId);
    CollectionView create(UUID workspaceId, CollectionCreateRequest request, Jwt actor, String correlationId);
}
