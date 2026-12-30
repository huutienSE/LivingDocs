package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.entity.RepositoryGrant;
import com.livingdocs.identity.entity.WorkspaceMembership;
import com.livingdocs.identity.model.AuthorityCommands.RequestRepositoryGrant;
import com.livingdocs.identity.model.AuthorityCommands.RevokeAuthority;
import com.livingdocs.identity.repository.RepositoryGrantRepository;
import com.livingdocs.identity.repository.WorkspaceRoleAssignmentRepository;
import com.livingdocs.identity.service.AuthorityScopeVerifier;
import com.livingdocs.identity.service.RepositoryGrantOperations;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static com.livingdocs.identity.service.impl.AuthorityInvariants.require;
import static com.livingdocs.identity.service.impl.AuthorityInvariants.required;

@Service
@RequiredArgsConstructor
public class RepositoryGrantOperationsImpl implements RepositoryGrantOperations {
    private final AuthorityInvariants checks;
    private final AuthorityScopeVerifier scope;
    private final WorkspaceRoleAssignmentRepository roles;
    private final RepositoryGrantRepository grants;
    private final EntityManager entities;


    // Technical Lead tự request.
// Kiểm membership là của chính actor và có TECHNICAL_LEAD ACTIVE.
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID requestPending(RequestRepositoryGrant command, UUID actorIdentityId) {
        checks.lockTenant(command.tenantId());
        WorkspaceMembership member = checks.activeWorkspaceMember(command.tenantId(),
                command.workspaceId(), command.workspaceMembershipId());
        // The operator CLI can have loaded this entity before taking the tenant lock.
        entities.refresh(member);
        require("ACTIVE".equals(member.getStatus()), "Active workspace membership required");
        require(member.getIdentityId().equals(actorIdentityId),
                "Technical Lead may request only for own membership");
        require(roles.findActive(command.tenantId(), java.util.Set.of(member.getWorkspaceMembershipId()))
                .stream().anyMatch(role -> "TECHNICAL_LEAD".equals(role.getRoleCode())),
                "Active TECHNICAL_LEAD role required");
        return persistPending(command, actorIdentityId, member);
    }


    // HTTP only. The provisioning CLI remains self-service.
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID requestPendingForLead(RequestRepositoryGrant command, UUID actorIdentityId) {
        checks.lockTenant(command.tenantId());
        scope.requireLeadGrantRequest(command.tenantId(), command.workspaceId(),
                command.workspaceMembershipId(), actorIdentityId);
        var recipient = checks.activeWorkspaceMember(command.tenantId(),
                command.workspaceId(), command.workspaceMembershipId());
        return persistPending(command, actorIdentityId, recipient);
    }

    // Tenant Owner request cho một thành viên Workspace.
    // Kiểm membership hợp lệ; quyền Owner đã được kiểm ở Service.
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID requestPendingForOwner(RequestRepositoryGrant command, UUID actorIdentityId) {
        checks.lockTenant(command.tenantId());
        WorkspaceMembership member = checks.activeWorkspaceMember(command.tenantId(),
                command.workspaceId(), command.workspaceMembershipId());
        return persistPending(command, actorIdentityId, member);
    }


    // Cả hai cuối cùng gọi:

    // Tạo RepositoryGrant ACTIVE/PENDING và INSERT xuống database.
    private UUID persistPending(RequestRepositoryGrant command, UUID actorIdentityId, WorkspaceMembership member) {
        required(command.repositoryConnectionId(), "repositoryConnectionId");
        require(command.provenance() != null && command.provenance().length() >= 10
                && command.provenance().length() <= 2000, "provenance must have 10..2000 characters");
        return grants.saveAndFlush(new RepositoryGrant(command.tenantId(), command.workspaceId(),
                member.getWorkspaceMembershipId(), command.repositoryConnectionId(), actorIdentityId,
                command.provenance())).getGrantId();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void verify(UUID tenantId, UUID grantId, long bindingRevision) {
        checks.lockTenant(tenantId);
        RepositoryGrant grant = grants.findById(required(grantId, "grantId"))
                .orElseThrow(() -> new IllegalArgumentException("Repository grant not found"));
        require(tenantId.equals(grant.getTenantId()), "Repository grant scope mismatch");
        checks.activeWorkspaceMember(tenantId, grant.getWorkspaceId(), grant.getWorkspaceMembershipId());
        grant.verifyFromS02(bindingRevision);
        grants.saveAndFlush(grant);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void revoke(RevokeAuthority command) {
        checks.lockTenant(command.tenantId());
        RepositoryGrant grant = grants.findById(required(command.targetId(), "targetId"))
                .orElseThrow(() -> new IllegalArgumentException("Repository grant not found"));
        require(command.tenantId().equals(grant.getTenantId()), "Repository grant scope mismatch");
        grant.revoke();
        grants.saveAndFlush(grant);
    }
}
