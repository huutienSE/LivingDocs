package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.DocumentDraftSourceResolver;
import com.livingdocs.document.client.DocumentDraftSourceResolver.Scope;
import com.livingdocs.document.client.DocumentDraftSourceResolver.Selection;
import com.livingdocs.document.client.DocumentDraftSourceResolver.Snapshot;
import com.livingdocs.document.client.S01DocumentCreationAuthorizationClient;
import com.livingdocs.document.dto.request.DocumentDraftRequest;
import com.livingdocs.document.dto.response.DocumentDraftCreatedResponse;
import com.livingdocs.document.entity.DocumentAuditEntity;
import com.livingdocs.document.entity.DocumentContentRevisionEntity;
import com.livingdocs.document.entity.DocumentDraftReceiptEntity;
import com.livingdocs.document.entity.DocumentEvidenceEntity;
import com.livingdocs.document.entity.DocumentVersionEntity;
import com.livingdocs.document.exception.DocumentCreationException;
import com.livingdocs.document.exception.DocumentDraftException;
import com.livingdocs.document.exception.ReviewAuthenticationRequiredException;
import com.livingdocs.document.exception.ReviewAuthorizationUnavailableException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewIdempotencyConflictException;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.mapper.DocumentReadMapper;
import com.livingdocs.document.model.AuthorizationDecision;
import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.CollectionJpaRepository;
import com.livingdocs.document.repository.DocumentDraftReceiptJpaRepository;
import com.livingdocs.document.repository.DocumentJpaRepository;
import com.livingdocs.document.repository.DocumentTemplateJpaRepository;
import com.livingdocs.document.repository.DocumentTemplateVersionJpaRepository;
import com.livingdocs.document.repository.DocumentVersionJpaRepository;
import com.livingdocs.document.repository.DocumentVersionRepository;
import com.livingdocs.document.security.DocumentReadPolicy;
import com.livingdocs.document.service.DocumentDraftService;
import jakarta.persistence.EntityManager;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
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
public class DocumentDraftServiceImpl implements DocumentDraftService {
    private final S01DocumentCreationAuthorizationClient authority;
    private final ObjectProvider<DocumentDraftSourceResolver> sourceResolvers;
    private final PlatformTransactionManager transactions;
    private final DocumentVersionRepository tenantContext;
    private final DocumentJpaRepository documents;
    private final CollectionJpaRepository collections;
    private final DocumentVersionJpaRepository versions;
    private final DocumentTemplateVersionJpaRepository templateVersions;
    private final DocumentTemplateJpaRepository templates;
    private final DocumentDraftReceiptJpaRepository receipts;
    private final EntityManager entities;
    private final DocumentReadMapper mapper;
    private final JsonMapper json;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public DocumentDraftCreatedResponse createDraft(UUID documentId, String idempotencyKey,
            DocumentDraftRequest request, Jwt jwt, String correlationId) {
        if (documentId == null || request == null || idempotencyKey == null
                || !idempotencyKey.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "A valid Idempotency-Key is required.");
        }

        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        var write = new TransactionTemplate(transactions);
        write.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);

        S01AccessContext actor;
        Scope scope;
        AuthorizationDecision decision;
        try {
            actor = authority.resolveAccessContext(jwt, correlationId);
            scope = read.execute(tx -> documentScope(documentId, actor, false));
            decision = authority.requireDocumentAuthor(scope.tenantId(), scope.workspaceId(),
                    scope.repositoryConnectionId(), jwt.getTokenValue(), correlationId);
        } catch (DocumentCreationException failure) {
            throw switch (failure.getErrorCode()) {
                case UNAUTHENTICATED -> new ReviewAuthenticationRequiredException();
                case DOCUMENT_CREATION_FORBIDDEN -> forbidden();
                default -> new ReviewAuthorizationUnavailableException();
            };
        }
        String fingerprint = fingerprint(request);
        var replay = write.execute(tx -> prepare(documentId, actor, scope, idempotencyKey, fingerprint, request));
        if (replay != null) {
            return replay;
        }

        var resolver = sourceResolvers.getIfAvailable();
        if (resolver == null) {
            throw DocumentDraftException.sourceUnavailable();
        }
        var selection = new Selection(scope, request.getTargetKind(), request.getTargetRef(), request.getExplicitSha());
        Snapshot source = verifiedSnapshot(selection, resolver.resolve(selection, correlationId));
        Instant capturedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        return write.execute(tx -> {
            // A concurrent create may have committed while this request was waiting on the resolver.
            var concurrentReplay = prepare(documentId, actor, scope, idempotencyKey, fingerprint, request);
            if (concurrentReplay != null) {
                return concurrentReplay;
            }
            return insertDraft(documentId, actor.identityId(), idempotencyKey, fingerprint, request,
                    source, capturedAt, decision, correlationId);
        });
    }

    private Scope documentScope(UUID documentId, S01AccessContext actor, boolean forUpdate) {
        UUID tenantId = actor.tenantId();
        var grants = DocumentReadPolicy.grants(actor);
        if (grants.isEmpty()) {
            throw notFound();
        }
        tenantContext.setTenant(tenantId);
        var document = (forUpdate ? documents.findByTenantIdAndIdForUpdate(tenantId, documentId)
                : documents.findByTenantIdAndId(tenantId, documentId)).orElseThrow(DocumentDraftServiceImpl::notFound);
        var collection = (forUpdate ? collections.findByTenantIdAndIdForShare(tenantId, document.getCollectionId())
                : collections.findByTenantIdAndId(tenantId, document.getCollectionId()))
                .orElseThrow(DocumentDraftServiceImpl::notFound);
        UUID workspace = collection.getWorkspaceId();
        UUID repository = document.getRepositoryConnectionId();
        if (!DocumentReadPolicy.permits(grants, workspace, repository)) {
            throw notFound();
        }
        if (actor.grants().stream().noneMatch(grant -> grant.workspaceId().equals(workspace)
                && grant.roles().contains("DEVELOPER")
                && grant.permissions().containsAll(Set.of("WORKSPACE_VIEW", "DOCUMENT_AUTHOR"))
                && (repository == null || grant.repositoryIds().contains(repository)))) {
            throw forbidden();
        }
        if (repository == null) {
            throw new DocumentDraftException(ReviewErrorCode.DOCUMENT_SOURCE_REQUIRED,
                    "A repository connection is required to create a manual draft.");
        }
        return new Scope(tenantId, workspace, repository);
    }

    private DocumentDraftCreatedResponse prepare(UUID documentId, S01AccessContext actor, Scope authorizedScope,
            String key, String fingerprint, DocumentDraftRequest request) {
        if (!authorizedScope.equals(documentScope(documentId, actor, true))) {
            throw notFound();
        }
        var receipt = receipts.findByTenantIdAndDocumentIdAndActorIdentityIdAndIdempotencyKey(
                actor.tenantId(), documentId, actor.identityId(), key);
        if (receipt.isPresent()) {
            if (!receipt.get().getRequestSha256().equals(fingerprint)) {
                throw new ReviewIdempotencyConflictException();
            }
            return json.readValue(receipt.get().getResponseSnapshot(), DocumentDraftCreatedResponse.class);
        }
        verifyTemplate(request.getTemplateVersionId(), authorizedScope);
        return null;
    }

    private void verifyTemplate(UUID templateVersionId, Scope scope) {
        if (templateVersionId == null) {
            return;
        }
        templateVersions.findByTenantIdAndId(scope.tenantId(), templateVersionId)
                .flatMap(version -> templates.findByTenantIdAndId(scope.tenantId(), version.getTemplateId()))
                .filter(template -> ("TENANT".equals(template.getScopeType()) && scope.tenantId().equals(template.getScopeRef()))
                        || ("WORKSPACE".equals(template.getScopeType()) && scope.workspaceId().equals(template.getScopeRef())))
                .orElseThrow(() -> new DocumentDraftException(ReviewErrorCode.TEMPLATE_VERSION_NOT_FOUND,
                        "Template version not found."));
    }

    private Snapshot verifiedSnapshot(Selection selection, Snapshot source) {
        if (source == null || !selection.scope().equals(source.scope())
                || selection.targetKind() != source.targetKind() || !selection.targetRef().equals(source.targetRef())
                || !DocumentDraftRequest.isCommitSha(source.resolvedSha())
                || source.configRevision() == null || source.configRevision().isBlank()
                || source.configRevision().length() > 255 || source.configRevision().indexOf(0) >= 0
                || !StandardCharsets.UTF_8.newEncoder().canEncode(source.configRevision())) {
            throw DocumentDraftException.sourceUnavailable();
        }
        String sha = source.resolvedSha().toLowerCase(Locale.ROOT);
        if (selection.explicitSha() != null && !selection.explicitSha().equals(sha)) {
            throw DocumentDraftException.staleSha();
        }
        return new Snapshot(source.scope(), source.targetKind(), source.targetRef(), sha, source.configRevision());
    }

    private DocumentDraftCreatedResponse insertDraft(UUID documentId, UUID actorId, String key, String fingerprint,
            DocumentDraftRequest request, Snapshot source, Instant capturedAt, AuthorizationDecision decision,
            String correlationId) {
        Scope scope = source.scope();
        UUID tenantId = scope.tenantId();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        int nextVersion = versions.findFirstByTenantIdAndDocumentIdOrderByVersionNoDesc(tenantId, documentId)
                .map(version -> Math.incrementExact(version.getVersionNo())).orElse(1);
        var version = DocumentVersionEntity.draft(documentId, nextVersion, request.getTemplateVersionId(),
                actorId, source, capturedAt, now);
        entities.persist(version);
        // The child rows reference the new version through database foreign keys.
        entities.flush();

        UUID versionId = version.getId();
        UUID contentId = UUID.randomUUID();
        entities.persist(DocumentContentRevisionEntity.builder()
                .id(contentId).tenantId(tenantId).versionId(versionId).revisionNo(1)
                .contentRef("urn:livingdocs:s04:content-revision:" + contentId)
                .content(request.getContent()).contentFormat(request.getContentFormat())
                .editorIdentityId(actorId).createdAt(now).build());
        // shortcut: Commit-level context only. Add separate file/symbol refs when a detailed producer is available.
        String sourceRef = "urn:livingdocs:s04:repository-connection:" + scope.repositoryConnectionId()
                + ":source:" + source.targetKind().name() + ":"
                + URLEncoder.encode(source.targetRef(), StandardCharsets.UTF_8) + ":commit:" + source.resolvedSha();
        var evidence = DocumentEvidenceEntity.forSource(
                tenantId, versionId, request.getSourceRelationship().getEvidenceType(), sourceRef, now);
        entities.persist(evidence);

        var response = mapper.draftCreated(version);
        entities.persist(DocumentDraftReceiptEntity.builder()
                .id(versionId).tenantId(tenantId).documentId(documentId).actorIdentityId(actorId)
                .idempotencyKey(key).requestSha256(fingerprint).responseSnapshot(json.writeValueAsString(response))
                .createdAt(now).build());
        var auditMetadata = json.createObjectNode()
                .put("authorizationDecisionId", decision.decisionId().toString())
                .put("authzRevision", decision.authzRevision())
                .put("contentRevisionId", contentId.toString())
                .put("evidenceId", evidence.getId().toString())
                .put("correlationId", correlationId);
        entities.persist(DocumentAuditEntity.builder()
                .id(UUID.randomUUID()).tenantId(tenantId).documentId(documentId).versionId(versionId)
                .workspaceId(scope.workspaceId()).repositoryConnectionId(scope.repositoryConnectionId())
                .actorRef(actorId.toString()).action("DOCUMENT_DRAFT_CREATED").newState(DocumentState.DRAFT)
                .sourceSha(source.resolvedSha()).metadataJson(auditMetadata.toString()).occurredAt(now).build());
        return response;
    }

    private String fingerprint(DocumentDraftRequest request) {
        // Keep the canonical array order stable so receipts survive process restarts and new releases.
        var payload = json.createArrayNode().add(request.getContent()).add(request.getContentFormat().name())
                .add(request.getTargetKind().name()).add(request.getTargetRef()).add(request.getExplicitSha())
                .add(request.getTemplateVersionId() == null ? null : request.getTemplateVersionId().toString())
                .add(request.getSourceRelationship().name());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(payload)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the Java runtime.", impossible);
        }
    }

    private static DocumentDraftException notFound() {
        return new DocumentDraftException(ReviewErrorCode.DOCUMENT_NOT_FOUND, "Document not found.");
    }

    private static DocumentDraftException forbidden() {
        return new DocumentDraftException(ReviewErrorCode.REVIEW_FORBIDDEN,
                "Developer author permission in the document scope is required.");
    }
}
