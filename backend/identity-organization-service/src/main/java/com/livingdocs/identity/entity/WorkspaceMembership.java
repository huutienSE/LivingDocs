package com.livingdocs.identity.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinColumns;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.DynamicUpdate;

@Entity
@Table(schema = "identity", name = "workspace_memberships")
@DynamicUpdate
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class WorkspaceMembership {

    public WorkspaceMembership(UUID tenantId, UUID workspaceId, UUID tenantMembershipId, UUID identityId) {
        this.workspaceMembershipId = UUID.randomUUID();
        this.tenantId = tenantId;
        this.workspaceId = workspaceId;
        this.tenantMembershipId = tenantMembershipId;
        this.identityId = identityId;
        this.status = "ACTIVE";
    }

    public void revoke() {
        if (!"ACTIVE".equals(status)) throw new IllegalStateException("Workspace membership is not active");
        status = "REVOKED";
        endedAt = Instant.now();
    }

    @Id
    @Column(name = "workspace_membership_id", nullable = false)
    private UUID workspaceMembershipId;

    @Column(name = "tenant_id")
    private UUID tenantId;

    @Column(name = "workspace_id")
    private UUID workspaceId;

    @Column(name = "tenant_membership_id")
    private UUID tenantMembershipId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumns({
        @JoinColumn(name = "tenant_id", referencedColumnName = "tenant_id", insertable = false, updatable = false),
        @JoinColumn(name = "tenant_membership_id", referencedColumnName = "membership_id", insertable = false, updatable = false)
    })
    private TenantMembership tenantMembership;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumns({
        @JoinColumn(name = "tenant_id", referencedColumnName = "tenant_id", insertable = false, updatable = false),
        @JoinColumn(name = "workspace_id", referencedColumnName = "workspace_id", insertable = false, updatable = false)
    })
    private Workspace workspace;

    @Column(name = "identity_id")
    private UUID identityId;

    @Column(name = "status")
    private String status;

    @Column(name = "role_set_version", updatable = false)
    private Long roleSetVersion = 0L;

    @Column(name = "ended_at")
    private Instant endedAt;

    // optimistic lock
    //tự tăng rowVersion mỗi khi update bản ghi
    @Version
    @Column(name = "row_version")
    private Long rowVersion;
}
