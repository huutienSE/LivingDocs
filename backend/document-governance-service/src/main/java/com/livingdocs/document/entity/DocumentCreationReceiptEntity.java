package com.livingdocs.document.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.*;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Persistable;

/** Durable idempotency receipt storing the original API-100 creation response snapshot. */
@Entity
@Table(schema = "document", name = "document_creation_receipts")
@Immutable
@Getter
@Builder
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class DocumentCreationReceiptEntity implements Persistable<UUID> {
    @Transient
    @Builder.Default
    private boolean newEntity = true;

    @Override
    public boolean isNew() {
        return newEntity;
    }

    @PostLoad
    @PostPersist
    private void markStored() {
        newEntity = false;
    }

    @Id
    @Column(name = "receipt_id")
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "actor_identity_id", nullable = false)
    private UUID actorIdentityId;

    @Column(name = "idempotency_key", nullable = false, length = 128)
    private String idempotencyKey;

    @Column(name = "document_id", nullable = false)
    private UUID documentId;

    @Column(name = "collection_id", nullable = false)
    private UUID collectionId;

    @Column(name = "repository_connection_id", nullable = false)
    private UUID repositoryConnectionId;

    @Column(name = "normalized_title", nullable = false, length = 500)
    private String normalizedTitle;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "response_snapshot", columnDefinition = "jsonb", nullable = false)
    private String responseSnapshot;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
