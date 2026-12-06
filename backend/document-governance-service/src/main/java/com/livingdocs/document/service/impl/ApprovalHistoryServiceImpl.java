package com.livingdocs.document.service.impl;

import com.livingdocs.document.config.ApprovalHistoryProperties;
import com.livingdocs.document.dto.request.ApprovalHistoryQuery;
import com.livingdocs.document.dto.response.ApprovalHistoryView;
import com.livingdocs.document.exception.DocumentVersionNotFoundException;
import com.livingdocs.document.exception.InsufficientReviewScopeException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.mapper.ApprovalHistoryMapper;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.ApprovalDecisionJpaRepository;
import com.livingdocs.document.repository.DocumentVersionRepository;
import com.livingdocs.document.security.DocumentReadPolicy;
import com.livingdocs.document.service.ApprovalHistoryService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class ApprovalHistoryServiceImpl implements ApprovalHistoryService {
    private static final Sort HISTORY_SORT = Sort.by("roundNo").ascending()
            .and(Sort.by("decidedAt").ascending())
            .and(Sort.by("id").ascending());

    private final DocumentVersionRepository versions;
    private final ApprovalDecisionJpaRepository decisions;
    private final ApprovalHistoryProperties properties;
    private final ApprovalHistoryMapper mapper;
    private final JsonMapper json;

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ApprovalHistoryView list(UUID versionId, S01AccessContext actor, ApprovalHistoryQuery query) {
        var grants = DocumentReadPolicy.grants(actor);
        if (grants.isEmpty()) {
            throw new InsufficientReviewScopeException();
        }
        int size = query.getSize() == null ? properties.getDefaultPageSize() : query.getSize();
        if (query.getPage() < 0 || size < 1 || size > properties.getMaxPageSize()
                || (long) query.getPage() * size > Integer.MAX_VALUE) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Invalid approval history page or size.");
        }
        versions.setTenant(actor.tenantId());
        versions.setQueryTimeout(properties.getQueryTimeoutMs());
        var version = versions.find(versionId, actor.tenantId(), false)
                .orElseThrow(DocumentVersionNotFoundException::new);
        if (!DocumentReadPolicy.permits(grants, version.workspaceId(), version.repositoryConnectionId())) {
            throw new DocumentVersionNotFoundException();
        }
        var page = decisions.findByTenantIdAndVersionId(actor.tenantId(), versionId,
                PageRequest.of(query.getPage(), size, HISTORY_SORT));
        var items = page.getContent().stream()
                .map(entity -> mapper.toItem(entity, json))
                .toList();
        return mapper.toView(version, items, page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }
}
