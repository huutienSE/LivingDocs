package com.livingdocs.document.service.impl;

import com.livingdocs.document.config.ReviewHistoryProperties;
import com.livingdocs.document.dto.request.ReviewHistoryQuery;
import com.livingdocs.document.dto.response.ReviewHistoryView;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.mapper.ReviewHistoryMapper;
import com.livingdocs.document.mapper.ContentProvenanceMapper;
import com.livingdocs.document.model.ReviewHistoryOrigin;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.*;
import com.livingdocs.document.security.DocumentReadPolicy;
import com.livingdocs.document.service.ReviewHistoryService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@Service @RequiredArgsConstructor
public class ReviewHistoryServiceImpl implements ReviewHistoryService {
    private final DocumentVersionRepository versions;
    private final ReviewHistoryJpaRepository history;
    private final ReviewHistoryProperties properties;
    private final ReviewHistoryMapper mapper;
    private final ContentProvenanceMapper provenance;
    private final DocumentContentRevisionJpaRepository contents;
    private final JsonMapper json;

    @Override @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ReviewHistoryView list(UUID versionId, S01AccessContext actor, ReviewHistoryQuery query) {
        var grants = DocumentReadPolicy.grants(actor);
        if (grants.isEmpty()) throw new InsufficientReviewScopeException();
        int size = query.getSize() == null ? properties.getDefaultPageSize() : query.getSize();
        if (query.getPage() < 0 || size < 1 || size > properties.getMaxPageSize()
                || (long) query.getPage() * size > Integer.MAX_VALUE)
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Invalid history page or size.");
        versions.setTenant(actor.tenantId());
        versions.setQueryTimeout(properties.getQueryTimeoutMs());
        var version = versions.find(versionId, actor.tenantId(), false).orElseThrow(DocumentVersionNotFoundException::new);
        if (!DocumentReadPolicy.permits(grants, version.workspaceId(), version.repositoryConnectionId()))
            throw new DocumentVersionNotFoundException();
        // Scope is current document/version access; no additional audit ACL or hidden row dropping.
        var page = history.findByTenantIdAndVersionId(actor.tenantId(), versionId,
                PageRequest.of(query.getPage(), size, Sort.by("occurredAt").ascending().and(Sort.by("id").ascending())));
        var ids = page.getContent().stream().filter(row -> row.getOrigin() == ReviewHistoryOrigin.CONTENT_REVISION)
                .map(row -> UUID.fromString(row.getId().substring("CONTENT_REVISION:".length()))).toList();
        var attributions = contents.findAllById(ids).stream().collect(java.util.stream.Collectors.toMap(
                com.livingdocs.document.entity.DocumentContentRevisionEntity::getId, provenance::toView));
        return mapper.toView(version, page.getContent().stream().map(row -> mapper.toResponse(row, json,
                row.getOrigin() == ReviewHistoryOrigin.CONTENT_REVISION
                        ? attributions.get(UUID.fromString(row.getId().substring("CONTENT_REVISION:".length()))) : null)).toList(),
                page.getNumber(), page.getSize(), page.getTotalElements());
    }
}
