package com.livingdocs.document.service.impl;

import com.livingdocs.document.config.ReviewCommentsProperties;
import com.livingdocs.document.dto.request.ReviewCommentCreate;
import com.livingdocs.document.dto.response.ReviewCommentView;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.mapper.ReviewCommentsMapper;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.*;
import com.livingdocs.document.security.DocumentReadPolicy;
import com.livingdocs.document.security.ReviewCommentWritePolicy;
import com.livingdocs.document.service.ReviewCommentCreateService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service @RequiredArgsConstructor
public class ReviewCommentCreateServiceImpl implements ReviewCommentCreateService {
    private final DocumentVersionRepository versions;
    private final ReviewCommentJpaRepository comments;
    private final DocumentAuditJpaRepository audits;
    private final ReviewCommentsMapper mapper;
    private final ReviewCommentsProperties properties;
    private final JsonMapper json;

    @Override @Transactional
    public ReviewCommentView create(UUID versionId, ReviewCommentCreate request, S01AccessContext actor, String correlationId) {
        var grants = ReviewCommentWritePolicy.grants(actor);
        if (grants.isEmpty()) throw new InsufficientReviewScopeException();
        versions.setTenant(actor.tenantId());
        versions.setQueryTimeout(properties.getQueryTimeoutMs());
        // The version lock serializes comments with PASS/RETURN; scope rows remain share-locked.
        var version = versions.find(versionId, actor.tenantId(), true).orElseThrow(DocumentVersionNotFoundException::new);
        if (!DocumentReadPolicy.permits(grants, version.workspaceId(), version.repositoryConnectionId()))
            throw new DocumentVersionNotFoundException();
        ReviewCommentWritePolicy.requireReview(version);
        // PostgreSQL timestamps have microsecond precision, so create/read responses use identical time values.
        var row = mapper.toEntity(request, UUID.randomUUID(), actor.tenantId(), versionId, actor.identityId(),
                Instant.now().truncatedTo(ChronoUnit.MICROS));
        comments.saveAndFlush(row);
        var metadata = new LinkedHashMap<String,Object>();
        metadata.put("commentId", row.getId());
        metadata.put("sectionRef", row.getSectionRef());
        metadata.put("previousReviewStage", version.reviewStage());
        metadata.put("newReviewStage", version.reviewStage());
        metadata.put("previousRevision", version.revision());
        metadata.put("newRevision", version.revision());
        metadata.put("correlationId", correlationId);
        audits.saveAndFlush(mapper.toAudit(version, row, json.writeValueAsString(metadata)));
        // Both INSERTs share this transaction/RLS connection; any failure rolls both back.
        // No state, stage, content, version revision, decision or source-validation record is changed.
        return mapper.toResponse(row);
    }
}
