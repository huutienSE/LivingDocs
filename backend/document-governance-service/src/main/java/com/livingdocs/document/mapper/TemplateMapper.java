package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.response.TemplateSummaryView;
import com.livingdocs.document.entity.DocumentTemplateEntity;
import com.livingdocs.document.entity.DocumentTemplateVersionEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class TemplateMapper {
    private final JsonMapper json;

    public TemplateSummaryView toSummary(DocumentTemplateEntity template, DocumentTemplateVersionEntity latest) {
        return new TemplateSummaryView(
                template.getId(),
                template.getScopeType(),
                template.getScopeRef(),
                template.getName(),
                template.getDocumentType(),
                template.getStatus(),
                latest.getId(),
                latest.getVersionNo(),
                template.getCreatedAt(),
                template.getUpdatedAt());
    }
}
