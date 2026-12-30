package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.service.AuthorityScopeVerifier;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import static com.livingdocs.identity.service.impl.AuthorityInvariants.require;

@Service
@RequiredArgsConstructor
public class AuthorityScopeVerifierImpl implements AuthorityScopeVerifier {
    private final JdbcTemplate jdbc;
    private final AuthorityInvariants checks;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requirePlatformProvisioning(UUID actor) {
        setLocal("app.identity_id", actor.toString());
        for (String permission : List.of("PLATFORM_TENANT_PROVISION", "PLATFORM_INITIAL_OWNER_ASSIGN")) {
            Boolean allowed = jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM identity.platform_role_assignments a
                      JOIN identity.role_permissions p ON p.role_code = a.role_code
                      WHERE a.identity_id = ? AND a.status = 'ACTIVE' AND p.permission_code = ?)
                    """, Boolean.class, actor, permission);
            require(Boolean.TRUE.equals(allowed), "Active Platform permission required: " + permission);
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireTenantOwner(UUID tenant, UUID actor, boolean ownershipChange) {
        if (ownershipChange) {
            setLocal("app.tenant_id", tenant.toString());
            checks.lockTenant(tenant);
        }
        requireOwnTenant(tenant, actor);

        // Kiểm actor có role TENANT_OWNER ACTIVE.
        Boolean owner = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM identity.tenant_role_assignments a
                  JOIN identity.tenant_memberships m ON m.tenant_id = a.tenant_id
                    AND m.membership_id = a.tenant_membership_id
                  WHERE a.tenant_id = ? AND m.identity_id = ? AND m.status = 'ACTIVE'
                    AND a.status = 'ACTIVE' AND a.role_code = 'TENANT_OWNER')
                """, Boolean.class, tenant, actor);
        require(Boolean.TRUE.equals(owner), "Active Tenant Owner assignment required");
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireLeadGrantRequest(UUID tenant, UUID workspace, UUID recipientId, UUID actor) {
        requireOwnTenant(tenant, actor);
        var leads = jdbc.queryForList("""
                SELECT m.workspace_membership_id FROM identity.workspace_memberships m
                JOIN identity.workspace_role_assignments r
                  ON r.tenant_id=m.tenant_id AND r.workspace_id=m.workspace_id
                 AND r.workspace_membership_id=m.workspace_membership_id
                WHERE m.tenant_id=? AND m.workspace_id=? AND m.identity_id=?
                  AND m.status='ACTIVE' AND r.status='ACTIVE' AND r.role_code='TECHNICAL_LEAD'
                """, UUID.class, tenant, workspace, actor);
        require(leads.size() == 1, "Active workspace Technical Lead required");
        checks.activeWorkspaceMember(tenant, workspace, leads.getFirst());
        var recipient = checks.activeWorkspaceMember(tenant, workspace, recipientId);
        checks.activeIdentity(recipient.getIdentityId());
        if (recipientId.equals(leads.getFirst())) return;
        Boolean eligible = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM identity.workspace_role_assignments
                  WHERE tenant_id=? AND workspace_id=? AND workspace_membership_id=?
                    AND status='ACTIVE' AND role_code IN ('DEVELOPER', 'STAFF', 'MANAGER'))
                """, Boolean.class, tenant, workspace, recipientId);
        require(Boolean.TRUE.equals(eligible), "Ineligible grant recipient");
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireOwnTechnicalLead(UUID tenant, UUID workspace, UUID memberId, UUID actor) {
        requireOwnTenant(tenant, actor);
        var member = checks.activeWorkspaceMember(tenant, workspace, memberId);
        require(actor.equals(member.getIdentityId()), "Technical Lead may request only for own membership");
        Boolean lead = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM identity.workspace_role_assignments
                  WHERE tenant_id = ? AND workspace_membership_id = ?
                    AND role_code = 'TECHNICAL_LEAD' AND status = 'ACTIVE')
                """, Boolean.class, tenant, memberId);
        require(Boolean.TRUE.equals(lead), "Active TECHNICAL_LEAD role required");
    }

    //kiem tra actor thuoc tenant nào
    private void requireOwnTenant(UUID tenant, UUID actor) {
        checks.activeIdentity(actor);
        setLocal("app.identity_id", actor.toString());// Đặt Identity để RLS cho phép đọc Membership của chính actor.
        // Tìm các Tenant mà actor đang có Membership ACTIVE.
        List<UUID> own = jdbc.queryForList("""
                SELECT tenant_id FROM identity.tenant_memberships
                WHERE identity_id = ? AND status = 'ACTIVE'
                """, UUID.class, actor);

        // đảm bảo danh sách vừa truy vấn phải có đúng 1 tenant đang ACTIVE thì mới pass
        require(own.size() == 1 && tenant.equals(own.getFirst()),
                "Active tenant membership required in target tenant");
        // Đặt Tenant scope cho các truy vấn RLS tiếp theo.
        setLocal("app.tenant_id", tenant.toString());

        // Xác nhận Tenant tồn tại và có status ACTIVE.
        checks.activeTenant(tenant);
    }

    private void setLocal(String key, String value) {
        jdbc.queryForObject("SELECT set_config(?, ?, true)", String.class, key, value);
    }
}
