package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.S01DocumentCreationAuthorizationClient;
import com.livingdocs.document.dto.request.DocumentCreateRequest;
import com.livingdocs.document.dto.response.DocumentCreatedResponse;
import com.livingdocs.document.entity.CollectionEntity;
import com.livingdocs.document.entity.DocumentAuditEntity;
import com.livingdocs.document.entity.DocumentCreationReceiptEntity;
import com.livingdocs.document.entity.DocumentEntity;
import com.livingdocs.document.exception.DocumentCreationException;
import com.livingdocs.document.mapper.DocumentCreationMapper;
import com.livingdocs.document.model.AuthorizationDecision;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.CollectionJpaRepository;
import com.livingdocs.document.repository.DocumentAuditJpaRepository;
import com.livingdocs.document.repository.DocumentCreationReceiptJpaRepository;
import com.livingdocs.document.repository.DocumentJpaRepository;
import com.livingdocs.document.service.DocumentCreationService;
import com.livingdocs.document.service.DocumentCreationSnapshotCodec;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Implements API-100 document creation with externalized S01 authorization, collection FOR SHARE
 * eligibility lock, atomic document + audit + idempotency receipt persistence, and safe race replay.
 */
@Service
@RequiredArgsConstructor
public class DocumentCreationServiceImpl implements DocumentCreationService {
    private static final Pattern IDEMPOTENCY_KEY_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");
    private static final String ACTIVE_STATUS = "ACTIVE";

    private final PlatformTransactionManager transactionManager;
    private final EntityManager entityManager;
    private final DocumentJpaRepository documentRepository;
    private final CollectionJpaRepository collectionRepository;
    private final DocumentCreationReceiptJpaRepository receiptRepository;
    private final DocumentAuditJpaRepository auditRepository;
    private final S01DocumentCreationAuthorizationClient authorizationClient;
    private final DocumentCreationMapper mapper;
    private final DocumentCreationSnapshotCodec snapshotCodec;
    private final JsonMapper jsonMapper;

    @Override
    public DocumentCreatedResponse createDocument(
            UUID workspaceId, String idempotencyKey, DocumentCreateRequest request, Jwt jwt, String correlationId) {
        validateInputs(workspaceId, idempotencyKey, request);
        String normalizedTitle = DocumentCreateRequest.normalizeTitle(request.getTitle());
        if (jwt == null || jwt.getTokenValue() == null || jwt.getTokenValue().isBlank()) {
            throw DocumentCreationException.unauthenticated();
        }

        // Execute S01 authority HTTP checks strictly outside any database transaction.
        S01AccessContext accessContext = authorizationClient.resolveAccessContext(jwt, correlationId);
        UUID tenantId = accessContext.tenantId();
        UUID actorIdentityId = accessContext.identityId();
        if (tenantId == null || actorIdentityId == null) {
            throw DocumentCreationException.authorizationUnavailable();
        }
        if (accessContext.grants().stream().noneMatch(grant ->
                workspaceId.equals(grant.workspaceId()) && grant.roles().contains("DEVELOPER")
                        && grant.permissions().containsAll(Set.of("WORKSPACE_VIEW", "DOCUMENT_AUTHOR"))
                        && grant.repositoryIds().contains(request.getRepositoryConnectionId()))) {
            throw DocumentCreationException.forbidden();
        }
        AuthorizationDecision decision = authorizationClient.requireDocumentAuthor(
                tenantId, workspaceId, request.getRepositoryConnectionId(), jwt.getTokenValue(), correlationId);

        TransactionTemplate writeTx = new TransactionTemplate(transactionManager);
        try {
            return writeTx.execute(status -> executeCreateOrReplay(
                    tenantId,
                    actorIdentityId,
                    workspaceId,
                    idempotencyKey,
                    normalizedTitle,
                    request.getCollectionId(),
                    request.getRepositoryConnectionId(),
                    correlationId,
                    decision));
        } catch (DataIntegrityViolationException ex) {
            // Write TX has rolled back; open a clean read-only TX to resolve concurrent idempotency race.
            TransactionTemplate readTx = new TransactionTemplate(transactionManager);
            readTx.setReadOnly(true);
            DocumentCreatedResponse raced = readTx.execute(status -> {
                activateTenantContext(tenantId);
                return receiptRepository
                        .findByTenantIdAndActorIdentityIdAndWorkspaceIdAndIdempotencyKey(
                                tenantId, actorIdentityId, workspaceId, idempotencyKey)
                        .map(receipt -> resolveReplayOrConflict(
                                receipt,
                                tenantId,
                                workspaceId,
                                normalizedTitle,
                                request.getCollectionId(),
                                request.getRepositoryConnectionId()))
                        .orElse(null);
            });
            if (raced != null) {
                return raced;
            }
            throw ex;
        }
    }

    private DocumentCreatedResponse executeCreateOrReplay(
            UUID tenantId,
            UUID actorIdentityId,
            UUID workspaceId,
            String idempotencyKey,
            String normalizedTitle,
            UUID collectionId,
            UUID repositoryConnectionId,
            String correlationId,
            AuthorizationDecision decision) {
        activateTenantContext(tenantId);

        var existingReceipt = receiptRepository.findByTenantIdAndActorIdentityIdAndWorkspaceIdAndIdempotencyKey(
                tenantId, actorIdentityId, workspaceId, idempotencyKey);
        if (existingReceipt.isPresent()) {
            return resolveReplayOrConflict(
                    existingReceipt.get(),
                    tenantId,
                    workspaceId,
                    normalizedTitle,
                    collectionId,
                    repositoryConnectionId);
        }

        // Re-verify target collection in the path workspace under FOR SHARE to serialize against archival/moves.
        CollectionEntity collection = collectionRepository
                .findByTenantIdAndIdForShare(tenantId, collectionId)
                .filter(candidate -> workspaceId.equals(candidate.getWorkspaceId()))
                .orElseThrow(DocumentCreationException::collectionNotFound);
        if (!collection.isEligibleForNewDocument()) {
            throw DocumentCreationException.collectionNotActive();
        }

        Instant now = Instant.now();
        UUID documentId = UUID.randomUUID();
        String ownershipRef = actorIdentityId.toString();

        DocumentEntity document = DocumentEntity.builder()
                .id(documentId)
                .tenantId(tenantId)
                .collectionId(collectionId)
                .repositoryConnectionId(repositoryConnectionId)
                .title(normalizedTitle)
                .ownershipRef(ownershipRef)
                .status(ACTIVE_STATUS)
                .createdAt(now)
                .updatedAt(now)
                .build();

        DocumentCreatedResponse response = mapper.toResponse(document, workspaceId);
        String snapshotJson = snapshotCodec.encode(response);

        DocumentCreationReceiptEntity receipt = DocumentCreationReceiptEntity.builder()
                .id(UUID.randomUUID())
                .tenantId(tenantId)
                .workspaceId(workspaceId)
                .actorIdentityId(actorIdentityId)
                .idempotencyKey(idempotencyKey)
                .documentId(documentId)
                .collectionId(collectionId)
                .repositoryConnectionId(repositoryConnectionId)
                .normalizedTitle(normalizedTitle)
                .responseSnapshot(snapshotJson)
                .createdAt(now)
                .build();

        String metadataJson = encodeAuditMetadata(collectionId, ownershipRef, idempotencyKey, correlationId, decision);
        DocumentAuditEntity audit = DocumentAuditEntity.documentCreated(
                UUID.randomUUID(),
                tenantId,
                documentId,
                workspaceId,
                repositoryConnectionId,
                ownershipRef,
                metadataJson,
                now);

        documentRepository.saveAndFlush(document);
        receiptRepository.saveAndFlush(receipt);
        auditRepository.saveAndFlush(audit);
        return response;
    }

    private DocumentCreatedResponse resolveReplayOrConflict(
            DocumentCreationReceiptEntity receipt,
            UUID tenantId,
            UUID workspaceId,
            String normalizedTitle,
            UUID collectionId,
            UUID repositoryConnectionId) {
        if (!Objects.equals(receipt.getNormalizedTitle(), normalizedTitle)
                || !Objects.equals(receipt.getCollectionId(), collectionId)
                || !Objects.equals(receipt.getRepositoryConnectionId(), repositoryConnectionId)) {
            throw DocumentCreationException.idempotencyConflict();
        }

        DocumentEntity document = documentRepository
                .findByTenantIdAndId(tenantId, receipt.getDocumentId())
                .orElseThrow(() -> DocumentCreationException.persistenceError(
                        "Idempotent document record is unavailable."));
        CollectionEntity collection = collectionRepository
                .findByTenantIdAndId(tenantId, receipt.getCollectionId())
                .orElse(null);

        if (!tenantId.equals(document.getTenantId())
                || !Objects.equals(document.getCollectionId(), receipt.getCollectionId())
                || !Objects.equals(document.getRepositoryConnectionId(), receipt.getRepositoryConnectionId())
                || collection == null
                || !workspaceId.equals(collection.getWorkspaceId())) {
            throw DocumentCreationException.forbidden();
        }

        return snapshotCodec.decode(receipt.getResponseSnapshot());
    }

    private void activateTenantContext(UUID tenantId) {
        entityManager
                .createNativeQuery("SELECT set_config('app.tenant_id', :tenantId, true)")
                .setParameter("tenantId", tenantId.toString())
                .getSingleResult();
    }

    private String encodeAuditMetadata(
            UUID collectionId,
            String ownershipRef,
            String idempotencyKey,
            String correlationId,
            AuthorizationDecision decision) {
        try {
            var node = jsonMapper.createObjectNode();
            node.put("collectionId", collectionId.toString());
            node.put("ownershipRef", ownershipRef);
            node.put("idempotencyKey", idempotencyKey);
            if (correlationId != null) {
                node.put("correlationId", correlationId);
            }
            node.put("authzDecisionId", decision.decisionId().toString());
            node.put("authzRevision", decision.authzRevision());
            return jsonMapper.writeValueAsString(node);
        } catch (RuntimeException ex) {
            throw DocumentCreationException.persistenceError("Document creation audit metadata could not be encoded.");
        }
    }

    private static void validateInputs(UUID workspaceId, String idempotencyKey, DocumentCreateRequest request) {
        if (workspaceId == null
                || request == null
                || request.getCollectionId() == null
                || request.getRepositoryConnectionId() == null) {
            throw DocumentCreationException.invalidRequest("Request fields or parameters are invalid.");
        }
        if (idempotencyKey == null || !IDEMPOTENCY_KEY_PATTERN.matcher(idempotencyKey).matches()) {
            throw DocumentCreationException.invalidRequest(
                    "Idempotency-Key header is required and must match ^[A-Za-z0-9._:-]{1,128}$.");
        }
    }
}
