package com.livingdocs.document.service.impl;

import com.livingdocs.document.config.ReviewCommentsProperties;
import com.livingdocs.document.dto.request.ReviewCommentsQuery;
import com.livingdocs.document.dto.response.ReviewCommentList;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.mapper.ReviewCommentsMapper;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.*;
import com.livingdocs.document.security.DocumentReadPolicy;
import com.livingdocs.document.service.ReviewCommentsService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;


@Service @RequiredArgsConstructor
public class ReviewCommentsServiceImpl implements ReviewCommentsService {
    private final DocumentVersionRepository versions;
    private final ReviewCommentJpaRepository comments;
    private final ReviewCommentsProperties properties;
    private final ReviewCommentsMapper mapper;


    @Override @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ReviewCommentList list(UUID versionId, S01AccessContext actor, ReviewCommentsQuery query) {
        var grants = DocumentReadPolicy.grants(actor);
        if (grants.isEmpty()) throw new InsufficientReviewScopeException();
        int size = query.getSize() == null ? properties.getDefaultPageSize() : query.getSize();
        if (query.getPage() < 0 || size < 1 || size > properties.getMaxPageSize()
                || (long) query.getPage() * size > Integer.MAX_VALUE)
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Invalid comments page or size.");
        versions.setTenant(actor.tenantId());
        versions.setQueryTimeout(properties.getQueryTimeoutMs());
        var version = versions.find(versionId, actor.tenantId(), false).orElseThrow(DocumentVersionNotFoundException::new);
        if (!DocumentReadPolicy.permits(grants, version.workspaceId(), version.repositoryConnectionId()))
            throw new DocumentVersionNotFoundException();
        // Scope is current document/version access; no additional audit ACL or hidden row dropping.
        var page = comments.findByTenantIdAndVersionId(actor.tenantId(), versionId,
                PageRequest.of(query.getPage(), size, Sort.by("createdAt").ascending().and(Sort.by("id").ascending())));
        return mapper.toList(version, page.getContent().stream().map(mapper::toResponse).toList(),
                page.getNumber(), page.getSize(), page.getTotalElements());
    }
}
