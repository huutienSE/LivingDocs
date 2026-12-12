package com.livingdocs.document.service.impl;

import com.livingdocs.document.dto.request.TemplateCreateRequest;
import com.livingdocs.document.dto.request.TemplatePatchRequest;
import com.livingdocs.document.dto.response.TemplateListPage;
import com.livingdocs.document.dto.response.TemplateView;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.service.TemplateService;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class TemplateServiceImpl implements TemplateService {
    @Override
    public TemplateListPage list(UUID workspaceId, int page, int size, String kind, S01AccessContext actor) {
        throw new UnsupportedOperationException("Slice 1 not yet implemented");
    }

    @Override
    public TemplateView detail(UUID templateId, S01AccessContext actor) {
        throw new UnsupportedOperationException("Slice 2 not yet implemented");
    }

    @Override
    public TemplateView create(UUID workspaceId, TemplateCreateRequest request, S01AccessContext actor,
            String correlationId) {
        throw new UnsupportedOperationException("Slice 3 not yet implemented");
    }

    @Override
    public TemplateView patch(UUID templateId, int expectedVersionNo, TemplatePatchRequest request,
            S01AccessContext actor, String correlationId) {
        throw new UnsupportedOperationException("Slice 4 not yet implemented");
    }
}
