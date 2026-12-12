package com.livingdocs.document.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

/** Read-only mapping for document collections used to verify workspace scope and eligibility. */
@Entity
@Table(schema = "document", name = "document_collections")
@Immutable
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CollectionEntity {
    @Id
    @Column(name = "collection_id")
    private UUID id;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "archived_at")
    private Instant archivedAt;

    public boolean isEligibleForNewDocument() {
        return "ACTIVE".equals(status) && archivedAt == null;
    }
}
