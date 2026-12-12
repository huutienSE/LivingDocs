package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.TemplateCreateRequest;
import com.livingdocs.document.dto.request.TemplatePatchRequest;
import com.livingdocs.document.dto.response.TemplateListPage;
import com.livingdocs.document.dto.response.TemplateView;
import com.livingdocs.document.model.S01AccessContext;
import java.util.UUID;

public interface TemplateService {
    TemplateListPage list(UUID workspaceId, int page, int size, String kind, S01AccessContext actor);

    TemplateView detail(UUID templateId, S01AccessContext actor);

    TemplateView create(UUID workspaceId, TemplateCreateRequest request, S01AccessContext actor, String correlationId);

    TemplateView patch(UUID templateId, int expectedVersionNo, TemplatePatchRequest request, S01AccessContext actor,
            String correlationId);
}
