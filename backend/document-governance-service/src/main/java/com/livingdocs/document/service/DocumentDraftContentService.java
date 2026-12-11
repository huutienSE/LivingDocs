package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.VersionContentPatch;
import com.livingdocs.document.dto.response.ReviewResponse;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

public interface DocumentDraftContentService {
    EditResult edit(UUID versionId, long expectedRevision, VersionContentPatch patch, Jwt jwt, String correlationId);

    record EditResult(ReviewResponse version, boolean changed) {}
}
