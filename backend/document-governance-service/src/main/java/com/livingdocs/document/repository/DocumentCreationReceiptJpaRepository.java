package com.livingdocs.document.repository;

import com.livingdocs.document.entity.DocumentCreationReceiptEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/** Repository for API-100 document creation idempotency receipts. */
public interface DocumentCreationReceiptJpaRepository extends JpaRepository<DocumentCreationReceiptEntity, UUID> {
    Optional<DocumentCreationReceiptEntity> findByTenantIdAndActorIdentityIdAndWorkspaceIdAndIdempotencyKey(
            UUID tenantId, UUID actorIdentityId, UUID workspaceId, String idempotencyKey);
}
