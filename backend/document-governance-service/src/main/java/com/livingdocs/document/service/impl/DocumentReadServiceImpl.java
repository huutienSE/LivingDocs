package com.livingdocs.document.service.impl;

import com.livingdocs.document.dto.response.DocumentVersionDetailsView;
import com.livingdocs.document.dto.response.DocumentVersionPage;
import com.livingdocs.document.dto.request.DocumentVersionsQuery;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import com.livingdocs.document.dto.response.DocumentDetailsView;
import com.livingdocs.document.dto.response.DocumentEvidenceView;
import com.livingdocs.document.dto.response.DocumentSummaryList;
import com.livingdocs.document.entity.DocumentEntity;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.mapper.DocumentReadMapper;
import com.livingdocs.document.mapper.ReviewContextMapper;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.*;
import com.livingdocs.document.security.DocumentReadPolicy;
import com.livingdocs.document.service.DocumentReadService;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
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
    private final DocumentContentRevisionJpaRepository contents;
    private final DocumentEvidenceJpaRepository evidence;
    private final ReviewContextMapper reviewContextMapper;

    @Override
    public DocumentDetailsView document(UUID documentId, S01AccessContext actor) {
        var document = scopedDocument(documentId, actor);
        var collection = collections.findByTenantIdAndId(actor.tenantId(), document.getCollectionId()).orElseThrow(DocumentReadServiceImpl::notFound);
        var latest = versions.findFirstByTenantIdAndDocumentIdOrderByVersionNoDesc(actor.tenantId(), documentId);
        return mapper.document(document, collection.getWorkspaceId(), latest.map(v -> v.getId()).orElse(null));
    }

    /**
     * Lists paginated workspace documents scoped by S01 repository grants and tenant RLS,
     * batch-loading each document's latestVersionId without N+1 queries.
     */
    @Override
    public DocumentSummaryList workspaceDocuments(UUID workspaceId, S01AccessContext actor,
            DocumentVersionsQuery query) {
        var allowedRepos = DocumentReadPolicy.permittedRepositories(actor, workspaceId)
                .orElseThrow(() -> new DocumentReadException(ReviewErrorCode.REVIEW_FORBIDDEN,
                        "Document read permission is required."));
        var pageable = versionPage(query, Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.asc("id")));
        // [Reused: DocumentVersionRepository.setTenant/setQueryTimeout] Enforces PostgreSQL RLS tenant context and read timeout
        scopes.setTenant(actor.tenantId());
        scopes.setQueryTimeout(2000);
        var page = allowedRepos.isEmpty()
                ? documents.findWorkspaceDocumentsWithoutRepositories(actor.tenantId(), workspaceId, pageable)
                : documents.findWorkspaceDocumentsWithRepositories(actor.tenantId(), workspaceId, allowedRepos, pageable);
        Map<UUID, UUID> latestVersionIds = page.isEmpty()
                ? Map.of()
                : versions.findLatestVersionIdsByTenantIdAndDocumentIds(
                        actor.tenantId(),
                        page.getContent().stream().map(DocumentEntity::getId).toList())
                        .stream()
                        .collect(Collectors.toMap(row -> (UUID) row[0], row -> (UUID) row[1]));
        // [Reused: DocumentReadMapper.document] Maps DocumentEntity + workspaceId + latestVersionId into DocumentDetailsView
        var items = page.getContent().stream()
                .map(doc -> mapper.document(doc, workspaceId, latestVersionIds.get(doc.getId())))
                .toList();
        return new DocumentSummaryList(items, page.getNumber(), page.getSize(), page.getTotalElements(), page.getTotalPages());
    }

    @Override
    public DocumentVersionPage versions(UUID documentId, S01AccessContext actor,
            DocumentVersionsQuery query) {
        scopedDocument(documentId, actor);
        var page = versions.findByTenantIdAndDocumentId(actor.tenantId(), documentId,
                versionPage(query, Sort.by("versionNo").descending()));
        return new DocumentVersionPage(documentId,
                page.getContent().stream().map(mapper::summary).toList(), page.getNumber(), page.getSize(), page.getTotalElements());
    }

    @Override
    public DocumentVersionDetailsView version(UUID versionId, S01AccessContext actor) {
        scopedVersion(versionId, actor);
        var version = versions.findById(versionId).orElseThrow(DocumentVersionNotFoundException::new);
        var content = contents.findFirstByTenantIdAndVersionIdOrderByRevisionNoDesc(actor.tenantId(), versionId).orElse(null);
        return mapper.version(version, content);
    }

    @Override
    public DocumentEvidenceView evidence(UUID versionId, S01AccessContext actor, DocumentVersionsQuery query) {
        var scope = scopedVersion(versionId, actor);
        var version = versions.findById(versionId).orElseThrow(DocumentVersionNotFoundException::new);
        var page = evidence.findByTenantIdAndVersionId(actor.tenantId(), versionId,
                versionPage(query, Sort.by(Sort.Order.desc("attachedAt"), Sort.Order.asc("id"))));
        return new DocumentEvidenceView(versionId, reviewContextMapper.binding(scope, version),
                page.map(reviewContextMapper::evidence).getContent(), page.getNumber(), page.getSize(),
                page.getTotalElements());
    }

    private DocumentVersion scopedVersion(UUID versionId, S01AccessContext actor) {
        var grants = DocumentReadPolicy.grants(actor);
        if (grants.isEmpty()) throw new DocumentReadException(ReviewErrorCode.REVIEW_FORBIDDEN, "Document read permission is required.");
        scopes.setTenant(actor.tenantId());
        scopes.setQueryTimeout(2000);
        var scope = scopes.find(versionId, actor.tenantId(), false).orElseThrow(DocumentVersionNotFoundException::new);
        if (!DocumentReadPolicy.permits(grants, scope.workspaceId(), scope.repositoryConnectionId())) throw new DocumentVersionNotFoundException();
        return scope;
    }

    private static PageRequest versionPage(DocumentVersionsQuery query, Sort order) {
        if (query.getPage() < 0 || query.getSize() < 1 || query.getSize() > 100
                || (long) query.getPage() * query.getSize() > Integer.MAX_VALUE)
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Invalid version page or size.");
        return PageRequest.of(query.getPage(), query.getSize(), order);
    }

    private DocumentEntity scopedDocument(UUID documentId, S01AccessContext actor) {
        var grants = DocumentReadPolicy.grants(actor);
        if (grants.isEmpty()) throw new DocumentReadException(ReviewErrorCode.REVIEW_FORBIDDEN, "Document read permission is required.");
        scopes.setTenant(actor.tenantId());
        scopes.setQueryTimeout(2000);
        var document = documents.findByTenantIdAndId(actor.tenantId(), documentId).orElseThrow(DocumentReadServiceImpl::notFound);
        var collection = collections.findByTenantIdAndId(actor.tenantId(), document.getCollectionId()).orElseThrow(DocumentReadServiceImpl::notFound);
        if (!DocumentReadPolicy.permits(grants, collection.getWorkspaceId(), document.getRepositoryConnectionId())) throw notFound();
        return document;
    }

    private static DocumentReadException notFound() {
        return new DocumentReadException(ReviewErrorCode.DOCUMENT_NOT_FOUND, "Document not found.");
    }
}
