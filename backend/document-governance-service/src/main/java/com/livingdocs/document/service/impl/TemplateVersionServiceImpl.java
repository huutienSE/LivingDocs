package com.livingdocs.document.service.impl;

import com.livingdocs.document.dto.request.DocumentVersionsQuery;
import com.livingdocs.document.dto.response.TemplateVersionPage;
import com.livingdocs.document.entity.DocumentTemplateEntity;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.*;
import com.livingdocs.document.security.DocumentReadPolicy;
import com.livingdocs.document.service.TemplateVersionService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class TemplateVersionServiceImpl implements TemplateVersionService {
    private final DocumentVersionRepository scopes;
    private final DocumentTemplateJpaRepository templates;
    private final DocumentTemplateVersionJpaRepository versions;

    @Override
    public TemplateVersionPage versions(UUID templateId, S01AccessContext actor,
            DocumentVersionsQuery query) {
        var grants = DocumentReadPolicy.grants(actor);
        if (grants.isEmpty())
            throw new DocumentReadException(ReviewErrorCode.REVIEW_FORBIDDEN,
                    "Document read permission is required.");

        if (query.getPage() < 0 || query.getSize() < 1 || query.getSize() > 100
                || (long) query.getPage() * query.getSize() > Integer.MAX_VALUE)
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST,
                    "Invalid version page or size.");

        scopes.setTenant(actor.tenantId());
        scopes.setQueryTimeout(2000);

        DocumentTemplateEntity template = templates
                .findByTenantIdAndId(actor.tenantId(), templateId)
                .orElseThrow(TemplateVersionServiceImpl::notFound);

        if (!"WORKSPACE".equals(template.getScopeType())
                || !DocumentReadPolicy.permits(grants, template.getScopeRef(), null))
            throw notFound();

        var page = versions.findByTenantIdAndTemplateId(actor.tenantId(), templateId,
                PageRequest.of(query.getPage(), query.getSize(),
                        Sort.by("versionNo").descending()));

        return new TemplateVersionPage(templateId,
                page.getContent().stream()
                        .map(v -> new TemplateVersionPage.Item(
                                v.getId(), v.getVersionNo(), v.getPublishedAt()))
                        .toList(),
                page.getNumber(), page.getSize(), page.getTotalElements());
    }

    private static DocumentReadException notFound() {
        return new DocumentReadException(ReviewErrorCode.DOCUMENT_NOT_FOUND,
                "Template not found.");
    }
}