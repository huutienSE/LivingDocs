package com.livingdocs.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.SourceType;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.generator.EventType;

/** Kết nối kho mã nguồn trong phạm vi một đơn vị và không gian làm việc. */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "repository_connections", schema = "repository",
        uniqueConstraints = {
            @UniqueConstraint(name = "uq_repository_connections_tenant_id", columnNames = {"tenant_id", "repository_connection_id"}),
            @UniqueConstraint(name = "uq_repository_connections_workspace_repo", columnNames = {"tenant_id", "workspace_id", "external_repo_id"})
        })
public class RepositoryConnectionEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "repository_connection_id", nullable = false)
    private UUID repositoryConnectionId;

    @Column(name = "tenant_id", nullable = false)
    private UUID tenantId;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "github_connection_id", nullable = false)
    private UUID githubConnectionId;

    @Column(name = "external_repo_id", nullable = false, length = 100)
    private String externalRepoId;

    @Column(name = "repository_full_name", length = 300)
    private String repositoryFullName;

    @Column(name = "default_branch", length = 255)
    private String defaultBranch;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "disconnected_at")
    private Instant disconnectedAt;

    @Column(name = "disconnect_reason", length = 500)
    private String disconnectReason;

    @Generated(event = EventType.INSERT)
    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp(source = SourceType.DB)
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public RepositoryConnectionEntity(UUID tenantId, UUID workspaceId, UUID githubConnectionId,
                                      String externalRepoId, String defaultBranch, String status) {
        this(tenantId, workspaceId, githubConnectionId, externalRepoId, null, defaultBranch, status);
    }

    public RepositoryConnectionEntity(UUID tenantId, UUID workspaceId, UUID githubConnectionId,
                                      String externalRepoId, String repositoryFullName, String defaultBranch,
                                      String status) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId");
        this.githubConnectionId = Objects.requireNonNull(githubConnectionId, "githubConnectionId");
        this.externalRepoId = Objects.requireNonNull(externalRepoId, "externalRepoId");
        this.repositoryFullName = repositoryFullName;
        this.defaultBranch = defaultBranch;
        this.status = Objects.requireNonNull(status, "status");
    }

    public void markDisconnected(Instant disconnectedAt, String reason) {
        this.status = "DISCONNECTED";
        this.disconnectedAt = disconnectedAt;
        this.disconnectReason = reason;
    }
}
