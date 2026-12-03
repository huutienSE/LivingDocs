package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.S01DocumentCreationAuthorizationClient;
import com.livingdocs.document.dto.request.VersionContentPatch;
import com.livingdocs.document.entity.DocumentAuditEntity;
import com.livingdocs.document.entity.DocumentContentRevisionEntity;
import com.livingdocs.document.exception.DocumentCreationException;
import com.livingdocs.document.exception.DocumentDraftContentException;
import com.livingdocs.document.exception.DocumentVersionNotFoundException;
import com.livingdocs.document.exception.ReviewAuthenticationRequiredException;
import com.livingdocs.document.exception.ReviewAuthorizationUnavailableException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRevisionConflictException;
import com.livingdocs.document.mapper.ReviewContextMapper;
import com.livingdocs.document.model.AuthorizationDecision;
import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.DocumentAuditJpaRepository;
import com.livingdocs.document.repository.DocumentContentRevisionJpaRepository;
import com.livingdocs.document.repository.DocumentVersionJpaRepository;
import com.livingdocs.document.repository.DocumentVersionRepository;
import com.livingdocs.document.security.DocumentReadPolicy;
import com.livingdocs.document.service.DocumentDraftContentService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class DocumentDraftContentServiceImpl implements DocumentDraftContentService {
    private final S01DocumentCreationAuthorizationClient authority;
    private final DocumentVersionRepository scopes;
    private final DocumentVersionJpaRepository versions;
    private final DocumentContentRevisionJpaRepository contents;
    private final DocumentAuditJpaRepository audits;
    private final ReviewContextMapper mapper;
    private final PlatformTransactionManager transactions;
    private final JsonMapper json;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public EditResult edit(UUID versionId, long expectedRevision, VersionContentPatch patch, Jwt jwt,
            String correlationId) {
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        S01AccessContext actor;
        AuthorizationDecision decision;
        try {
            actor = authority.resolveAccessContext(jwt, correlationId);
            var scope = read.execute(tx -> scopedDraft(versionId, actor, false));
            decision = authority.requireDocumentAuthor(scope.tenantId(), scope.workspaceId(),
                    scope.repositoryConnectionId(), jwt.getTokenValue(), correlationId);
        } catch (DocumentCreationException failure) {
            throw switch (failure.getErrorCode()) {
                case UNAUTHENTICATED -> new ReviewAuthenticationRequiredException();
                case DOCUMENT_CREATION_FORBIDDEN -> forbidden();
                default -> new ReviewAuthorizationUnavailableException();
            };
        }

        var write = new TransactionTemplate(transactions);
        write.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        try {
            return write.execute(tx -> save(versionId, expectedRevision, patch.getContent(), actor, decision, correlationId));
        } catch (PessimisticLockingFailureException failure) {
            throw new DocumentDraftContentException(ReviewErrorCode.CONCURRENT_REVIEW,
                    "The draft is being updated. Reload its current revision and retry.");
        }
    }

    private DocumentVersion scopedDraft(UUID versionId, S01AccessContext actor, boolean lock) {
        var grants = DocumentReadPolicy.grants(actor);
        if (grants.isEmpty()) {
            throw new DocumentVersionNotFoundException();
        }
        scopes.setTenant(actor.tenantId());
        scopes.setQueryTimeout(2000);
        var version = scopes.find(versionId, actor.tenantId(), lock).orElseThrow(DocumentVersionNotFoundException::new);
        if (!DocumentReadPolicy.permits(grants, version.workspaceId(), version.repositoryConnectionId())) {
            throw new DocumentVersionNotFoundException();
        }
        if (actor.grants().stream().noneMatch(grant -> grant.workspaceId().equals(version.workspaceId())
                && grant.roles().contains("DEVELOPER")
                && grant.permissions().containsAll(Set.of("WORKSPACE_VIEW", "DOCUMENT_AUTHOR"))
                && (version.repositoryConnectionId() == null || grant.repositoryIds().contains(version.repositoryConnectionId())))) {
            throw forbidden();
        }
        return version;
    }

    private EditResult save(UUID versionId, long expectedRevision, String replacement, S01AccessContext actor,
            AuthorizationDecision decision, String correlationId) {
        var before = scopedDraft(versionId, actor, true);
        if (!decision.appliesTo(before, "DOCUMENT_AUTHOR")) {
            throw new DocumentVersionNotFoundException();
        }
        if (before.revision() != expectedRevision) {
            throw new ReviewRevisionConflictException();
        }
        if (before.state() != DocumentState.DRAFT || before.reviewStage() != null) {
            throw new DocumentDraftContentException(ReviewErrorCode.STATE_TRANSITION_FORBIDDEN,
                    "Only a Draft can be edited.");
        }
        var current = contents.findFirstByTenantIdAndVersionIdOrderByRevisionNoDesc(actor.tenantId(), versionId)
                .orElseThrow(DocumentDraftContentServiceImpl::snapshotUnavailable);
        if (current.getContent() == null || current.getContentFormat() == null) {
            throw snapshotUnavailable();
        }
        var versionRow = versions.findById(versionId).orElseThrow(DocumentVersionNotFoundException::new);
        if (current.getContent().equals(replacement)) {
            return new EditResult(mapper.version(before, versionRow), false);
        }
        if (current.getRevisionNo() == Integer.MAX_VALUE || before.revision() == Long.MAX_VALUE) {
            throw new DocumentDraftContentException(ReviewErrorCode.PERSISTENCE_ERROR,
                    "The next draft revision could not be allocated.");
        }

        UUID contentId = UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        var next = contents.saveAndFlush(DocumentContentRevisionEntity.builder()
                .id(contentId).tenantId(actor.tenantId()).versionId(versionId).revisionNo(current.getRevisionNo() + 1)
                .contentRef("urn:livingdocs:s04:content-revision:" + contentId)
                .content(replacement).contentFormat(current.getContentFormat())
                .editorIdentityId(actor.identityId()).createdAt(now).build());
        var after = scopes.draftContentEdited(before);
        appendAudit(before, after, current, next, actor.identityId(), decision, correlationId);
        return new EditResult(mapper.version(after, versionRow), true);
    }

    private void appendAudit(DocumentVersion before, DocumentVersion after, DocumentContentRevisionEntity current,
            DocumentContentRevisionEntity next, UUID editor, AuthorizationDecision decision, String correlationId) {
        var metadata = json.createObjectNode()
                .put("editorRole", "DEVELOPER")
                .put("baseContentRevisionId", current.getId().toString())
                .put("baseContentRevisionNo", current.getRevisionNo())
                .put("contentRevisionId", next.getId().toString())
                .put("contentRevisionNo", next.getRevisionNo())
                .put("previousRevision", before.revision())
                .put("newRevision", after.revision())
                .putNull("previousReviewStage")
                .putNull("newReviewStage")
                .put("authorizationDecisionId", decision.decisionId().toString())
                .put("authzRevision", decision.authzRevision())
                .put("correlationId", correlationId);
        audits.saveAndFlush(DocumentAuditEntity.builder().id(UUID.randomUUID()).tenantId(before.tenantId())
                .documentId(before.documentId()).versionId(before.id()).workspaceId(before.workspaceId())
                .repositoryConnectionId(before.repositoryConnectionId()).actorRef(editor.toString())
                .action("DOCUMENT_DRAFT_CONTENT_UPDATED").previousState(before.state()).newState(after.state())
                .sourceSha(before.sourceSha()).occurredAt(next.getCreatedAt()).metadataJson(metadata.toString()).build());
    }

    private static DocumentDraftContentException forbidden() {
        return new DocumentDraftContentException(ReviewErrorCode.REVIEW_FORBIDDEN,
                "Developer author permission in the document scope is required.");
    }

    private static DocumentDraftContentException snapshotUnavailable() {
        return new DocumentDraftContentException(ReviewErrorCode.EDIT_SNAPSHOT_UNAVAILABLE,
                "A readable canonical content snapshot and format are required.");
    }
}
