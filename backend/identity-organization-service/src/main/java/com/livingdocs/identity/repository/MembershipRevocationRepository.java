package com.livingdocs.identity.repository;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Called after the membership update has been flushed, with the tenant lock held. */
@Repository
@RequiredArgsConstructor
public class MembershipRevocationRepository {
    private final JdbcTemplate jdbc;

    public void revokeUnderTenantMembership(UUID tenantId, UUID tenantMembershipId) {
        jdbc.update("""
                UPDATE identity.workspace_memberships
                SET status = 'REVOKED', ended_at = CURRENT_TIMESTAMP, row_version = row_version + 1
                WHERE tenant_id = ? AND tenant_membership_id = ? AND status = 'ACTIVE'
                """, tenantId, tenantMembershipId);
        revokeWorkspaceRolesAndGrants(tenantId, tenantMembershipId, null);
        jdbc.update("""
                UPDATE identity.tenant_role_assignments
                SET status = 'REVOKED', ended_at = CURRENT_TIMESTAMP, row_version = row_version + 1
                WHERE tenant_id = ? AND tenant_membership_id = ? AND status = 'ACTIVE'
                """, tenantId, tenantMembershipId);
    }

    public void revokeUnderWorkspaceMembership(UUID tenantId, UUID workspaceMembershipId) {
        revokeWorkspaceRolesAndGrants(tenantId, null, workspaceMembershipId);
    }

    private void revokeWorkspaceRolesAndGrants(UUID tenantId, UUID tenantMembershipId, UUID workspaceMembershipId) {
        jdbc.update("""
                UPDATE identity.repository_grants g
                SET status = 'REVOKED', ended_at = CURRENT_TIMESTAMP, row_version = g.row_version + 1
                FROM identity.workspace_memberships m
                WHERE g.tenant_id = m.tenant_id AND g.workspace_id = m.workspace_id
                  AND g.workspace_membership_id = m.workspace_membership_id AND g.status = 'ACTIVE'
                  AND m.tenant_id = ?
                  AND (m.tenant_membership_id = ? OR m.workspace_membership_id = ?)
                """, tenantId, tenantMembershipId, workspaceMembershipId);
        // V9 updates the workspace membership version, so this runs after the JPA flush.
        jdbc.update("""
                UPDATE identity.workspace_role_assignments r
                SET status = 'REVOKED', ended_at = CURRENT_TIMESTAMP, row_version = r.row_version + 1
                FROM identity.workspace_memberships m
                WHERE r.tenant_id = m.tenant_id AND r.workspace_id = m.workspace_id
                  AND r.workspace_membership_id = m.workspace_membership_id AND r.status = 'ACTIVE'
                  AND m.tenant_id = ?
                  AND (m.tenant_membership_id = ? OR m.workspace_membership_id = ?)
                """, tenantId, tenantMembershipId, workspaceMembershipId);
    }
}
