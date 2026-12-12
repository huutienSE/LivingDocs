package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.TemplateCloneRequest;
import com.livingdocs.document.dto.response.TemplateCloneResponse;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

public interface TemplateCloneService {
    TemplateCloneResponse clone(UUID templateId, TemplateCloneRequest request,
            Jwt actor, String correlationId);
}
