package com.livingdocs.document.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** API-128 export request, append-only. S02 executes the Git export later; S04 only queues it. */
@Entity
@Table(schema = "document", name = "version_exports")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class VersionExportEntity {
    public static final String QUEUED = "QUEUED";

    @Id
    @Column(name = "export_id", updatable = false)
    private UUID id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(name = "document_version_id", nullable = false, updatable = false)
    private UUID documentVersionId;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Column(name = "repository_connection_id", nullable = false, updatable = false)
    private UUID repositoryConnectionId;

    @Column(name = "requested_by_identity_id", nullable = false, updatable = false)
    private UUID requestedByIdentityId;

    @Column(name = "idempotency_key", nullable = false, length = 128, updatable = false)
    private String idempotencyKey;

    @Column(name = "request_fingerprint", nullable = false, length = 64, updatable = false)
    private String requestFingerprint;

    @Column(name = "target_branch", nullable = false, length = 255, updatable = false)
    private String targetBranch;

    @Column(name = "status", nullable = false, length = 32, updatable = false)
    private String status;

    @Column(name = "correlation_id", nullable = false, length = 64, updatable = false)
    private String correlationId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public static VersionExportEntity queued(UUID tenantId, UUID documentVersionId, UUID workspaceId,
                                             UUID repositoryConnectionId, UUID requestedByIdentityId,
                                             String idempotencyKey, String requestFingerprint, String targetBranch,
                                             String correlationId, Instant now) {
        var entity = new VersionExportEntity();
        entity.id = UUID.randomUUID();
        entity.tenantId = tenantId;
        entity.documentVersionId = documentVersionId;
        entity.workspaceId = workspaceId;
        entity.repositoryConnectionId = repositoryConnectionId;
        entity.requestedByIdentityId = requestedByIdentityId;
        entity.idempotencyKey = idempotencyKey;
        entity.requestFingerprint = requestFingerprint;
        entity.targetBranch = targetBranch;
        entity.status = QUEUED;
        entity.correlationId = correlationId;
        entity.createdAt = now;
        return entity;
    }
}
