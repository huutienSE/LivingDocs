package com.livingdocs.document.service;

import com.livingdocs.document.dto.response.RevalidationResultView;
import com.livingdocs.document.dto.response.SuccessResponse;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

public interface DocumentRevalidationService {
    SuccessResponse<RevalidationResultView> revalidate(UUID versionId, long revision, Jwt jwt, String correlation);
}
