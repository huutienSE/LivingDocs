package com.livingdocs.document.repository;

import com.livingdocs.document.entity.DocumentDraftReceiptEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DocumentDraftReceiptJpaRepository extends JpaRepository<DocumentDraftReceiptEntity, UUID> {
    Optional<DocumentDraftReceiptEntity> findByTenantIdAndDocumentIdAndActorIdentityIdAndIdempotencyKey(
            UUID tenantId, UUID documentId, UUID actorIdentityId, String idempotencyKey);
}
