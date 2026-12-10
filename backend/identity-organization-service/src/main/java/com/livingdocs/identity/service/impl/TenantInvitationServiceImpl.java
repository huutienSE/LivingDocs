package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.entity.Identity;
import com.livingdocs.identity.exception.AdminConflictException;
import com.livingdocs.identity.exception.AuthorityException;
import com.livingdocs.identity.model.AuthorityCommands.AddTenantMember;
import com.livingdocs.identity.model.EmailNormalization;
import com.livingdocs.identity.repository.IdentityRepository;
import com.livingdocs.identity.repository.TenantInvitationRepository;
import com.livingdocs.identity.repository.TenantMembershipRepository;
import com.livingdocs.identity.security.AuthorityWriteContext;
import com.livingdocs.identity.security.TenantContext;
import com.livingdocs.identity.service.AuthorityScopeVerifier;
import com.livingdocs.identity.service.TenantInvitationService;
import com.livingdocs.identity.service.TenantMembershipOperations;
import com.livingdocs.identity.dto.response.TenantInvitationResponse;
import com.livingdocs.identity.dto.response.OwnerInvitationPageResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class TenantInvitationServiceImpl implements TenantInvitationService {
    private final AuthorityWriteContext writer;
    private final AuthorityScopeVerifier scope;
    private final TenantContext tenantContext;
    private final TenantInvitationRepository invitations;
    private final TenantMembershipRepository memberships;
    private final TenantMembershipOperations memberOperations;
    private final IdentityRepository identities;
    @Value("${livingdocs.invitation.ttl:7d}")
    private Duration ttl;

    @Override
    public OwnerInvitationPageResponse listForOwner(UUID actor, UUID tenantId, int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Invalid pagination");
        return tenantContext.readInTenantForActor(actor, tenantId, () -> {
            try { scope.requireTenantOwner(tenantId, actor, false); }
            catch (IllegalArgumentException ex) { throw new AuthorityException("TENANT_OWNER_REQUIRED"); }
            return invitations.listForOwner(tenantId, page, size);
        });
    }

    @Override
    public void invite(UUID actor, UUID tenantId, String email) {
        String normalized = normalize(email);
        writer.asHuman(tenantId, actor, "Invite registered Tenant member",
                () -> requireOwner(tenantId, actor), //chẹck policy, kiểm quyển trước khi ghi
                () -> { // thực hiện nghiệp vụ ghi sau khi được phép ghi
                    // Unknown/inactive recipients and existing members receive the same 202.
                    Identity recipient = identities.findByNormalizedEmail(normalized).orElse(null);
                    if (recipient == null || !"ACTIVE".equals(recipient.getStatus())
                            || memberships.findActive(tenantId, recipient.getIdentityId()).isPresent()) {
                        return null;
                    }

                    // 3. Chuyển Invitation PENDING đã hết hạn sang EXPIRED.
                    invitations.expirePending(tenantId, normalized);

                    // 4. Tạo Invitation PENDING cho recipient.
                    invitations.insertPending(tenantId, normalized, recipient.getIdentityId(),
                            actor, Instant.now().plus(ttl));
                    return null;
                });
    }

    @Override
    public List<TenantInvitationResponse> listOwn(UUID actor) {
        // 1. Kiểm tra Identity của actor còn ACTIVE.
        // Actor có thể chưa thuộc Tenant nào.
        tenantContext.currentTenant(actor); // also validates active Identity

        // 2. Mở transaction đọc theo Identity của actor.
        // Chạy invitations.visibleForRecipient() trong transaction đó.
        // Trả về danh sách Invitation mà actor được phép xem.
        return tenantContext.readForIdentity(actor, invitations::visibleForRecipient);
    }

    @Override
    public UUID accept(UUID actor, UUID invitationId) {
        // 1. Kiểm Identity ACTIVE, không bắt buộc đã có Tenant.
        tenantContext.currentTenant(actor);

        // 2. Đọc Invitation mà actor được phép xem
        // lúc này visable sẽ được gán là obj Invitation hoặc sẽ ném exception
        var visible = tenantContext.readForIdentity(actor,
                () -> invitations.visible(invitationId).orElseThrow(() ->
                        new AuthorityException("INVITATION_NOT_AVAILABLE"))); // lambda này sẽ thực thi qua readForIdentityvà trả về đó chính là 1 obj Invitation

        try {
            return writer.asHuman(visible.tenantId(), actor, "Accept own Tenant invitation",
                () -> {
                    // thưc hiện query để lấy ra Invatation
                    var current = invitations.visible(invitationId).orElseThrow(() ->
                            new AuthorityException("INVITATION_NOT_AVAILABLE"));

                    // xác nhận actor đang muốn accept có khớp với các thông tin nằm trong invatation đã lưu trước đó trong db không
                    // actor là ngừoi đang thực hiện acept, current là cái lấy từ db đã lưu
                    verifyRecipient(current.recipientId(), current.email(), actor);
                },
                () -> {
                    // tương tự cách hiểu của visibla những bên trong lock có true, khóa hàng để tránh hai request Accept cùng xử lý.
                    //vẫn trả về 1 Invatation, pessimistic locking (FOR UPDATE)
                    var locked = invitations.lock(invitationId).orElseThrow(() ->
                            new AuthorityException("INVITATION_NOT_AVAILABLE"));

                    verifyRecipient(locked.recipientId(), locked.email(), actor);

                    // kiểm tra xem actor đã có trong một tenant trước đó rồi
                    var existing = memberships.findActive(locked.tenantId(), actor);

                    // đọc xem trạng thái của Invatation đó đã được chấp nhận vào 1 lời mời trước đó và đã được ACCEPT ACTIVE trong teannt rồi
                    // invatation đã được accept rồi ==> trả về membership hiện tại
                    if ("ACCEPTED".equals(locked.status()) && existing.isPresent()) {
                        return existing.orElseThrow().getMembershipId();
                    }
                    // hết hạn
                    if (!"PENDING".equals(locked.status())
                            || !locked.expiresAt().isAfter(Instant.now())) {
                        throw new AdminConflictException("Invitation unavailable");
                    }
                    // đã tồn tại ở tenant khác ròi
                    if (existing.isPresent()) {
                        throw new AdminConflictException("Active membership already exists");
                    }
                    // Gọi domain operation PR1 để tạo Tenant Membership ACTIVE.
                    //lưu DB
                    UUID membershipId = memberOperations.add(new AddTenantMember(locked.tenantId(), actor));
                    invitations.accept(invitationId); // thực hiện update DB PENDIGN -> ACCPEPT và
                    return membershipId;
                });
        } catch (DataIntegrityViolationException ex) {
            // The global unique ACTIVE-membership index decides a cross-Tenant race.
            throw new AdminConflictException("Active membership conflict");
        } catch (DataAccessException ex) {
            if (ex.getMostSpecificCause() instanceof java.sql.SQLException sql && "P1947".equals(sql.getSQLState())) {
                throw new AdminConflictException("Identity or Tenant is not eligible for membership admission");
            }
            throw ex;
        }
    }

    @Override
    public void cancel(UUID actor, UUID tenantId, String email) {
        String normalized = normalize(email);
        writer.asHuman(tenantId, actor, "Cancel Tenant invitation",
                () -> requireOwner(tenantId, actor), () -> {
                    invitations.cancelPending(tenantId, normalized);
                    return null;
                });
    }

    private void verifyRecipient(UUID recipientId, String email, UUID actor) {
        Identity identity = identities.findById(actor).orElseThrow(() ->
                new AuthorityException("INVITATION_NOT_AVAILABLE"));
        if (recipientId == null || !recipientId.equals(actor)
                || !"ACTIVE".equals(identity.getStatus())
                || !normalize(identity.getEmail()).equals(email)) {
            throw new AuthorityException("INVITATION_NOT_AVAILABLE");
        }
    }

    private void requireOwner(UUID tenantId, UUID actor) {
        try {
            // Kiểm actor có TENANT_OWNER ACTIVE trong Tenant không.
            // true = yêu cầu khóa Tenant trước khi kiểm Owner.
            scope.requireTenantOwner(tenantId, actor, true);
        } catch (IllegalArgumentException ex) {
            throw new AuthorityException("TENANT_OWNER_REQUIRED");
        }
    }

    private String normalize(String email) {
        if (email == null) throw new IllegalArgumentException("Email is required");
        String value = EmailNormalization.trimOuterSpaces(email).toLowerCase(Locale.ROOT);
        if (value.isBlank() || value.length() > 320) {
            throw new IllegalArgumentException("Email is invalid");
        }
        return value;
    }
}
