package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.DocumentVersionsQuery;
import com.livingdocs.document.dto.response.TemplateVersionPage;
import com.livingdocs.document.model.S01AccessContext;
import java.util.UUID;

public interface TemplateVersionService {
    TemplateVersionPage versions(UUID templateId, S01AccessContext actor, DocumentVersionsQuery query);
}