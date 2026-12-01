package com.livingdocs.document.service.impl;

import com.livingdocs.document.dto.response.DocumentDetailsView;
import com.livingdocs.document.entity.DocumentEntity;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.mapper.DocumentReadMapper;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.*;
import com.livingdocs.document.security.DocumentReadPolicy;
import com.livingdocs.document.service.DocumentReadService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service @RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class DocumentReadServiceImpl implements DocumentReadService {
    private final DocumentVersionRepository scopes;
    private final DocumentJpaRepository documents;
    private final CollectionJpaRepository collections;
    private final DocumentVersionJpaRepository versions;
    private final DocumentReadMapper mapper;

    @Override
    public DocumentDetailsView document(UUID documentId, S01AccessContext actor) {
        var document = scopedDocument(documentId, actor);
        var collection = collections.findByTenantIdAndId(actor.tenantId(), document.getCollectionId()).orElseThrow(DocumentReadServiceImpl::notFound);
        var latest = versions.findFirstByTenantIdAndDocumentIdOrderByVersionNoDesc(actor.tenantId(), documentId);
        return mapper.document(document, collection.getWorkspaceId(), latest.map(v -> v.getId()).orElse(null));
    }

    private DocumentEntity scopedDocument(UUID documentId, S01AccessContext actor) {
        var grants = DocumentReadPolicy.grants(actor);
        if (grants.isEmpty()) throw new ReviewRequestException(ReviewErrorCode.REVIEW_FORBIDDEN, "Document read permission is required.");
        scopes.setTenant(actor.tenantId());
        scopes.setQueryTimeout(2000);
        var document = documents.findByTenantIdAndId(actor.tenantId(), documentId).orElseThrow(DocumentReadServiceImpl::notFound);
        var collection = collections.findByTenantIdAndId(actor.tenantId(), document.getCollectionId()).orElseThrow(DocumentReadServiceImpl::notFound);
        if (!DocumentReadPolicy.permits(grants, collection.getWorkspaceId(), document.getRepositoryConnectionId())) throw notFound();
        return document;
    }

    private static ReviewRequestException notFound() {
        return new ReviewRequestException(ReviewErrorCode.DOCUMENT_NOT_FOUND, "Document not found.");
    }
}
