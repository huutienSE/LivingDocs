package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.dto.response.WorkspaceMembershipResponse;
import com.livingdocs.identity.entity.TenantMembership;
import com.livingdocs.identity.entity.Identity;
import com.livingdocs.identity.entity.WorkspaceMembership;
import com.livingdocs.identity.entity.WorkspaceRoleAssignment;
import com.livingdocs.identity.exception.AdminConflictException;
import com.livingdocs.identity.exception.AdminPreconditionException;
import com.livingdocs.identity.exception.AuthorityException;
import com.livingdocs.identity.model.AuthorityCommands.AddWorkspaceMember;
import com.livingdocs.identity.model.AuthorityCommands.AssignWorkspaceRole;
import com.livingdocs.identity.model.AuthorityCommands.RevokeAuthority;
import com.livingdocs.identity.repository.RoleCatalogRepository;
import com.livingdocs.identity.repository.TenantMembershipRepository;
import com.livingdocs.identity.repository.IdentityRepository;
import com.livingdocs.identity.repository.WorkspaceMembershipRepository;
import com.livingdocs.identity.repository.WorkspaceRoleAssignmentRepository;
import com.livingdocs.identity.security.AuthorityWriteContext;
import com.livingdocs.identity.security.TenantContext;
import com.livingdocs.identity.service.AuthorityScopeVerifier;
import com.livingdocs.identity.service.WorkspaceAuthorityOperations;
import com.livingdocs.identity.service.WorkspaceMembershipAdministrationService;
import java.util.HashSet;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class WorkspaceMembershipAdministrationServiceImpl
        implements WorkspaceMembershipAdministrationService {
    private final TenantContext reads;
    private final AuthorityWriteContext writer;
    private final AuthorityScopeVerifier scope;
    private final AuthorityInvariants checks;
    private final TenantMembershipRepository tenantMembers;
    private final IdentityRepository identities;
    private final WorkspaceMembershipRepository members;
    private final WorkspaceRoleAssignmentRepository assignments;
    private final RoleCatalogRepository catalog;
    private final WorkspaceAuthorityOperations operations;
    private final JdbcTemplate jdbc;

    @Override
    public List<WorkspaceMembershipResponse> list(UUID actor, UUID tenantId, UUID workspaceId) {
        return reads.readInTenant(tenantId, () -> {
            requireOwner(tenantId, actor, false);
            checks.activeWorkspace(tenantId, workspaceId);
            List<WorkspaceMembership> scoped = members.findEffectiveInWorkspace(tenantId, workspaceId);
            Map<UUID, String> emails = identities.findAllById(scoped.stream()
                    .map(WorkspaceMembership::getIdentityId).toList()).stream()
                    .collect(Collectors.toMap(Identity::getIdentityId, Identity::getEmail));
            return scoped.stream().map(m -> response(m, m.getRoleSetVersion(), emails)).toList();
        });
    }

    @Override
    public WorkspaceMembershipResponse add(UUID actor, UUID tenantId, UUID workspaceId, UUID tenantMembershipId) {
        try {
            return writer.asHuman(tenantId, actor, "Add Workspace membership",
                    () -> requireOwner(tenantId, actor, true),
                    () -> {
                        // kiểm tra workspace phải nằm đúng tenant và active
                        checks.activeWorkspace(tenantId, workspaceId);

                        // kiemtra tenant membership cũng pahir thuoc dung tenant
                        TenantMembership parent = tenantMembers.findById(tenantMembershipId)
                                .orElseThrow(() -> new AuthorityException("MEMBERSHIP_NOT_AVAILABLE"));
                        if (!tenantId.equals(parent.getTenantId())
                                || !"ACTIVE".equals(parent.getStatus())) {
                            throw new AuthorityException("MEMBERSHIP_NOT_AVAILABLE");
                        }

                        // tao workspace membership
                        UUID id = operations.addMember(new AddWorkspaceMember(
                                tenantId, workspaceId, parent.getIdentityId(), tenantMembershipId));
                        return response(members.findById(id).orElseThrow(), 0);
                    });
        } catch (DataIntegrityViolationException ex) {
            throw new AdminConflictException("Workspace member already active");
        }
    }

    @Override
    public void revoke(UUID actor, UUID tenantId, UUID workspaceId, UUID workspaceMembershipId) {
        writer.asHuman(tenantId, actor, "Revoke Workspace membership",
                () -> requireOwner(tenantId, actor, true), () -> {
                    try {
                        checks.activeWorkspaceMember(tenantId, workspaceId, workspaceMembershipId);
                    } catch (IllegalArgumentException ex) {
                        throw new AuthorityException("MEMBERSHIP_NOT_AVAILABLE");
                    }
                    operations.revokeMember(new RevokeAuthority(tenantId, workspaceMembershipId));
                    return null;
                });
    }

    @Override
    public WorkspaceMembershipResponse replaceRoles(UUID actor, UUID tenantId, UUID workspaceId,
            UUID workspaceMembershipId, long expectedVersion, // Version client đang biết
                                                    List<String> roleCodes) {
        if (expectedVersion < 0 || roleCodes == null
                || roleCodes.stream().anyMatch(code -> code == null || code.isBlank())
                || new HashSet<>(roleCodes).size() != roleCodes.size()) {
            throw new IllegalArgumentException("Invalid role set or If-Match");
        }
        return writer.asHuman(tenantId, actor, "Replace Workspace role set",
                () -> requireOwner(tenantId, actor, true),
                () -> {
                    WorkspaceMembership member;
                    try {
                        member = checks.activeWorkspaceMember(tenantId, workspaceId, workspaceMembershipId);
                    } catch (IllegalArgumentException ex) {
                        throw new AuthorityException("MEMBERSHIP_NOT_AVAILABLE");
                    }
                    //Kiểm từng role có thuộc Workspace Catalog không
                    for (String code : roleCodes) {
                        if (catalog.findById(code).filter(r -> "WORKSPACE".equals(r.getScopeType())).isEmpty()) {
                            throw new IllegalArgumentException("Role outside Workspace catalog");
                        }
                    }

                    //CAS / Optimistic Concurrency Control,
                    try {
                        jdbc.queryForObject("""
                                UPDATE identity.workspace_memberships
                                SET role_set_version=role_set_version+1, row_version=row_version+1
                                WHERE tenant_id=? AND workspace_id=? AND workspace_membership_id=?
                                  AND status='ACTIVE' AND role_set_version=?
                                RETURNING role_set_version
                                """, Long.class, tenantId, workspaceId, workspaceMembershipId,
                                expectedVersion);
                    } catch (EmptyResultDataAccessException ex) {
                        throw new AdminPreconditionException();
                    }
                    // lấy danh sách role hiện tại
                    List<WorkspaceRoleAssignment> previous = assignments.findActiveForMember(tenantId, workspaceMembershipId);
                    Set<String> requested = Set.copyOf(roleCodes);
                    Set<String> active = new HashSet<>();
                    for (WorkspaceRoleAssignment assignment : previous) {
                        active.add(assignment.getRoleCode());
                        if (!requested.contains(assignment.getRoleCode())) {
                            operations.revokeRole(new RevokeAuthority(tenantId, assignment.getAssignmentId()));
                        }
                    }
                    for (String code : roleCodes) {
                        if (!active.contains(code)) {
                            operations.assignRole(new AssignWorkspaceRole(
                                    tenantId, workspaceId, workspaceMembershipId, code));
                        }
                    }


                    Long finalVersion = jdbc.queryForObject("""
                            SELECT role_set_version FROM identity.workspace_memberships
                            WHERE tenant_id=? AND workspace_id=? AND workspace_membership_id=?
                            """, Long.class, tenantId, workspaceId, workspaceMembershipId);
                    return response(member, finalVersion);
                });
    }

    @Override
    public List<String> roleCatalog(UUID actor, UUID tenantId, UUID workspaceId) {
        return reads.readInTenant(tenantId, () -> {
            requireOwner(tenantId, actor, false);
            checks.activeWorkspace(tenantId, workspaceId);
            return catalog.findByScopeTypeOrderByRoleCode("WORKSPACE").stream()
                    .map(role -> role.getRoleCode()).toList();
        });
    }

    private void requireOwner(UUID tenantId, UUID actor, boolean ownershipChange) {
        try {
            scope.requireTenantOwner(tenantId, actor, ownershipChange);
        } catch (IllegalArgumentException ex) {
            throw new AuthorityException("TENANT_OWNER_REQUIRED");
        }
    }

    private WorkspaceMembershipResponse response(WorkspaceMembership member, long version) {
        Identity identity = identities.findById(member.getIdentityId())
                .orElseThrow(() -> new IllegalStateException("Workspace member Identity unavailable"));
        return response(member, version, Map.of(identity.getIdentityId(), identity.getEmail()));
    }

    private WorkspaceMembershipResponse response(WorkspaceMembership member, long version, Map<UUID, String> emails) {
        String email = emails.get(member.getIdentityId());
        if (email == null) throw new IllegalStateException("Workspace member Identity unavailable");
        List<String> roles = assignments.findActiveForMember(
                member.getTenantId(), member.getWorkspaceMembershipId()).stream()
                .map(WorkspaceRoleAssignment::getRoleCode).sorted().toList();
        return new WorkspaceMembershipResponse(member.getWorkspaceMembershipId(), member.getTenantId(),
                member.getWorkspaceId(), member.getTenantMembershipId(), member.getIdentityId(), email,
                member.getStatus(), roles, version);
    }
}
