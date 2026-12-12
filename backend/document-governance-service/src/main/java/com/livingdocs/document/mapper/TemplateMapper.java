package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.request.TemplatePlaceholderDto;
import com.livingdocs.document.dto.request.TemplateSectionDto;
import com.livingdocs.document.dto.response.TemplateSummaryView;
import com.livingdocs.document.dto.response.TemplateView;
import com.livingdocs.document.entity.DocumentTemplateEntity;
import com.livingdocs.document.entity.DocumentTemplateVersionEntity;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class TemplateMapper {
    private static final TypeReference<List<TemplateSectionDto>> SECTIONS_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<TemplatePlaceholderDto>> PLACEHOLDERS_TYPE = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> RULES_TYPE = new TypeReference<>() {};

    private final JsonMapper json;

    public TemplateSummaryView toSummary(DocumentTemplateEntity template, DocumentTemplateVersionEntity latest) {
        return new TemplateSummaryView(
                template.getId(),
                template.getScopeType(),
                template.getScopeRef(),
                template.getName(),
                template.getDocumentType(),
                template.getStatus(),
                latest == null ? null : latest.getId(),
                latest == null ? 0 : latest.getVersionNo(),
                template.getCreatedAt(),
                template.getUpdatedAt());
    }

    public TemplateView toView(DocumentTemplateEntity template, DocumentTemplateVersionEntity version) {
        return new TemplateView(
                template.getId(),
                template.getScopeType(),
                template.getScopeRef(),
                template.getName(),
                template.getDocumentType(),
                template.getStatus(),
                version.getId(),
                version.getVersionNo(),
                version.getStructureRef(),
                parseJson(version.getSectionsJson(), SECTIONS_TYPE, List.of()),
                parseJson(version.getPlaceholdersJson(), PLACEHOLDERS_TYPE, List.of()),
                parseJson(version.getFormattingRulesJson(), RULES_TYPE, Map.of()),
                version.getPublishedAt(),
                template.getCreatedAt(),
                template.getUpdatedAt());
    }

    private <T> T parseJson(String raw, TypeReference<T> type, T fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return json.readValue(raw, type);
    }
}
