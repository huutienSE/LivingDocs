package com.livingdocs.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Generated;
import org.hibernate.generator.EventType;

/** Append-only business audit record for repository connection operations (D08). */
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@Entity
@Table(name = "repository_connection_audits", schema = "repository")
public class RepositoryConnectionAuditEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "audit_id", nullable = false, updatable = false)
    private UUID auditId;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Column(name = "actor_identity_id", nullable = false, updatable = false)
    private UUID actorIdentityId;

    @Column(name = "action", nullable = false, updatable = false, length = 64)
    private String action;

    @Column(name = "github_connection_id", nullable = false, updatable = false)
    private UUID githubConnectionId;

    @Column(name = "repository_connection_id", nullable = false, updatable = false)
    private UUID repositoryConnectionId;

    @Column(name = "external_installation_ref", nullable = false, updatable = false, length = 255)
    private String externalInstallationRef;

    @Column(name = "external_repo_id", nullable = false, updatable = false, length = 100)
    private String externalRepoId;

    @Column(name = "outcome", nullable = false, updatable = false, length = 16)
    private String outcome;

    @Column(name = "correlation_id", nullable = false, updatable = false, length = 64)
    private String correlationId;

    @Generated(event = EventType.INSERT)
    @Column(name = "occurred_at", nullable = false, insertable = false, updatable = false)
    private Instant occurredAt;

    public RepositoryConnectionAuditEntity(UUID tenantId, UUID workspaceId, UUID actorIdentityId, String action,
                                           UUID githubConnectionId, UUID repositoryConnectionId,
                                           String externalInstallationRef, String externalRepoId,
                                           String outcome, String correlationId) {
        this.tenantId = Objects.requireNonNull(tenantId, "tenantId");
        this.workspaceId = Objects.requireNonNull(workspaceId, "workspaceId");
        this.actorIdentityId = Objects.requireNonNull(actorIdentityId, "actorIdentityId");
        this.action = Objects.requireNonNull(action, "action");
        this.githubConnectionId = Objects.requireNonNull(githubConnectionId, "githubConnectionId");
        this.repositoryConnectionId = Objects.requireNonNull(repositoryConnectionId, "repositoryConnectionId");
        this.externalInstallationRef = Objects.requireNonNull(externalInstallationRef, "externalInstallationRef");
        this.externalRepoId = Objects.requireNonNull(externalRepoId, "externalRepoId");
        this.outcome = Objects.requireNonNull(outcome, "outcome");
        this.correlationId = Objects.requireNonNull(correlationId, "correlationId");
    }
}
