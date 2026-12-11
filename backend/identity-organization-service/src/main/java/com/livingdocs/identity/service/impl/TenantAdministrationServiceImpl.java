package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.dto.response.TenantMembershipResponse;
import com.livingdocs.identity.entity.TenantMembership;
import com.livingdocs.identity.entity.Identity;
import com.livingdocs.identity.exception.AdminConflictException;
import com.livingdocs.identity.exception.AuthorityException;
import com.livingdocs.identity.model.AuthorityCommands.RevokeAuthority;
import com.livingdocs.identity.repository.TenantMembershipRepository;
import com.livingdocs.identity.repository.IdentityRepository;
import com.livingdocs.identity.security.AuthorityWriteContext;
import com.livingdocs.identity.security.TenantContext;
import com.livingdocs.identity.service.AuthorityScopeVerifier;
import com.livingdocs.identity.service.TenantAdministrationService;
import com.livingdocs.identity.service.TenantMembershipOperations;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class TenantAdministrationServiceImpl implements TenantAdministrationService {
    private final TenantContext reads;
    private final AuthorityWriteContext writer;
    private final AuthorityScopeVerifier scope;
    private final TenantMembershipRepository members;
    private final IdentityRepository identities;
    private final TenantMembershipOperations operations;

    @Override
    public List<TenantMembershipResponse> listMembers(UUID actor, UUID tenantId) {
        return reads.readInTenant(tenantId, () -> {
            // 2. Kiểm actor có quyền TENANT_OWNER ACTIVE.
            requireOwner(tenantId, actor, false);
            // 3. Lấy Membership của Tenant, sắp xếp theo joinedAt.
            List<TenantMembership> scoped = members.findByTenantIdOrderByJoinedAtAsc(tenantId);
            Map<UUID, String> emails = identities.findAllById(scoped.stream()
                    .map(TenantMembership::getIdentityId).toList()).stream()
                    .collect(Collectors.toMap(Identity::getIdentityId, Identity::getEmail));
            return scoped.stream().map(member -> response(member, emails)).toList();
        });
    }

    @Override
    public void revokeMember(UUID actor, UUID tenantId, UUID membershipId) {
        writer.asHuman(tenantId, actor, "Revoke Tenant membership",
                () -> requireOwner(tenantId, actor, true),
                () -> {
                    // lấy ra thông tin của 1 membership
                    TenantMembership member = members.findById(membershipId)
                            .orElseThrow(() -> new AuthorityException("MEMBERSHIP_NOT_AVAILABLE"));
                    //
                    if (!tenantId.equals(member.getTenantId())) {
                        throw new AuthorityException("MEMBERSHIP_NOT_AVAILABLE");
                    }
                    if (!"ACTIVE".equals(member.getStatus())) {
                        throw new AdminConflictException("Membership not active");
                    }

                    try {
                        operations.revokeMember(new RevokeAuthority(tenantId, membershipId), actor);
                    } catch (IllegalArgumentException ex) {
                        throw new AdminConflictException("Membership revocation conflicts with owner invariant");
                    }
                    return null;
                });
    }

    private void requireOwner(UUID tenantId, UUID actor, boolean ownershipChange) {
        try {
            scope.requireTenantOwner(tenantId, actor, ownershipChange);
        } catch (IllegalArgumentException ex) {
            throw new AuthorityException("TENANT_OWNER_REQUIRED");
        }
    }

    private TenantMembershipResponse response(TenantMembership member, Map<UUID, String> emails) {
        String email = emails.get(member.getIdentityId());
        if (email == null) throw new IllegalStateException("Tenant member Identity unavailable");
        return new TenantMembershipResponse(member.getMembershipId(), member.getTenantId(),
                member.getIdentityId(), email, member.getStatus(), member.getJoinedAt());
    }
}
