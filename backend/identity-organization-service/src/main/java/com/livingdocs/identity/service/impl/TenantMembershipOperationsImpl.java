package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.entity.TenantMembership;
import com.livingdocs.identity.entity.TenantRoleAssignment;
import com.livingdocs.identity.model.AuthorityCommands.AddTenantMember;
import com.livingdocs.identity.model.AuthorityCommands.AssignTenantOwner;
import com.livingdocs.identity.model.AuthorityCommands.RevokeAuthority;
import com.livingdocs.identity.repository.MembershipRevocationRepository;
import com.livingdocs.identity.repository.TenantMembershipRepository;
import com.livingdocs.identity.repository.TenantRoleAssignmentRepository;
import com.livingdocs.identity.service.TenantMembershipOperations;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static com.livingdocs.identity.service.impl.AuthorityInvariants.require;
import static com.livingdocs.identity.service.impl.AuthorityInvariants.required;

@Service
@RequiredArgsConstructor
public class TenantMembershipOperationsImpl implements TenantMembershipOperations {
    private final AuthorityInvariants checks;
    private final TenantMembershipRepository members;
    private final TenantRoleAssignmentRepository roles;
    private final MembershipRevocationRepository revocations;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID add(AddTenantMember command) {
        checks.lockTenant(command.tenantId());
        checks.activeTenant(command.tenantId());
        checks.activeIdentity(command.identityId());
        require(members.findActive(command.tenantId(), command.identityId()).isEmpty(),
                "Active membership already exists");
        // 4. Tạo TenantMembership, lưu DB và trả membershipId.
        return members.saveAndFlush(new TenantMembership(command.tenantId(), command.identityId())).getMembershipId();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public UUID assignOwner(AssignTenantOwner command) {
        checks.lockTenant(command.tenantId());
        checks.activeTenant(command.tenantId());
        checks.activeIdentity(command.identityId());
        TenantMembership member = members.findActive(command.tenantId(), required(command.identityId(), "identityId"))
                .orElseThrow(() -> new IllegalArgumentException("Active tenant membership required"));
        return roles.saveAndFlush(new TenantRoleAssignment(command.tenantId(), member.getMembershipId(),
                "TENANT_OWNER")).getAssignmentId();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void revokeMember(RevokeAuthority command, UUID actorIdentityId) {
        // 1. Bắt buộc chạy trong transaction hiện có.
        // Khóa Tenant để tránh các thao tác Owner đồng thời.
        checks.lockTenant(command.tenantId());
        // 2. Tìm Membership cần thu hồi theo ID.
        // required() kiểm targetId không null.
        TenantMembership member = members.findById(required(command.targetId(), "targetId"))
                .orElseThrow(() -> new IllegalArgumentException("Tenant membership not found"));
        require(command.tenantId().equals(member.getTenantId()), "Tenant membership scope mismatch");
        require(!actorIdentityId.equals(member.getIdentityId()), "Actor cannot revoke own membership");

        // kiểm tra xem membership đang muốn revoke này có đang là TENANT_OWNER
        if (roles.findActive(command.tenantId(), member.getMembershipId()).stream()
                .anyMatch(role -> "TENANT_OWNER".equals(role.getRoleCode()))) {

            // 6. Nếu là Owner, Tenant phải còn ít nhất 1 Owner khác.
            require(checks.activeOwnerCount(command.tenantId(), member.getMembershipId()) > 0, "Cannot revoke last Tenant Owner");
        }
        // 7. Chuyển Membership ACTIVE -> REVOKED.
        member.revoke();

        members.saveAndFlush(member);
        revocations.revokeUnderTenantMembership(member.getTenantId(), member.getMembershipId());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void revokeOwner(RevokeAuthority command) {
        checks.lockTenant(command.tenantId());
        TenantRoleAssignment role = roles.findById(required(command.targetId(), "targetId"))
                .orElseThrow(() -> new IllegalArgumentException("Tenant role not found"));
        require(command.tenantId().equals(role.getTenantId()) && "TENANT_OWNER".equals(role.getRoleCode()),
                "Tenant Owner assignment required");
        require(checks.activeOwnerCount(command.tenantId(), role.getTenantMembershipId()) > 0, "Cannot revoke last Tenant Owner");
        role.revoke();
        roles.saveAndFlush(role);
    }
}
