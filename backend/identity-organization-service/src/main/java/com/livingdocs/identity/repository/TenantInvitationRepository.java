package com.livingdocs.identity.repository;

import com.livingdocs.identity.dto.response.TenantInvitationResponse;
import com.livingdocs.identity.dto.response.OwnerInvitationResponse;
import com.livingdocs.identity.dto.response.OwnerInvitationPageResponse;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Scoped SQL is used for the pending uniqueness and accept row lock. */
@Repository
@RequiredArgsConstructor
public class TenantInvitationRepository {
    private final JdbcTemplate jdbc;

    public record Invitation(UUID id, UUID tenantId, String email, UUID recipientId,
                             String status, Instant expiresAt) {}

    public OwnerInvitationPageResponse listForOwner(UUID tenantId, int page, int size) {
        Long count = jdbc.queryForObject("""
                SELECT count(*) FROM identity.tenant_invitations WHERE tenant_id = ?
                """, Long.class, tenantId);
        List<OwnerInvitationResponse> items = jdbc.query("""
                SELECT invitation_id, tenant_id, recipient_email_normalized, status,
                       expires_at, created_at
                FROM identity.tenant_invitations
                WHERE tenant_id = ?
                ORDER BY created_at DESC, invitation_id DESC
                LIMIT ? OFFSET ?
                """, (rs, row) -> new OwnerInvitationResponse(
                rs.getObject("invitation_id", UUID.class), rs.getObject("tenant_id", UUID.class),
                rs.getString("recipient_email_normalized"), rs.getString("status"),
                rs.getTimestamp("expires_at").toInstant(),
                rs.getTimestamp("created_at").toInstant()), tenantId, size, (long) page * size);
        return new OwnerInvitationPageResponse(items, count == null ? 0 : count, page, size);
    }

    public List<TenantInvitationResponse> visibleForRecipient() {
        // Query các Invitation còn PENDING và chưa hết hạn.
        return jdbc.query("""
                SELECT invitation_id, tenant_id, status, expires_at
                FROM identity.tenant_invitations
                WHERE status = 'PENDING' AND expires_at > now()
                ORDER BY created_at DESC
                """, (rs, row) -> new TenantInvitationResponse( // RowMapper: chuyển mỗi dòng SQL thành Response DTO.
                rs.getObject("invitation_id", UUID.class),
                rs.getObject("tenant_id", UUID.class),
                rs.getString("status"),
                rs.getTimestamp("expires_at").toInstant()));
    }

    public Optional<Invitation> visible(UUID invitationId) {
        return find(invitationId, false);
    }

    public Optional<Invitation> lock(UUID invitationId) {
        return find(invitationId, true);
    }

    // trả vè thong tin của row invitationId
    private Optional<Invitation> find(UUID invitationId, boolean locked) {
        var rows = jdbc.query("""
                SELECT invitation_id, tenant_id, recipient_email_normalized,
                       recipient_identity_id, status, expires_at
                FROM identity.tenant_invitations WHERE invitation_id = ?
                """ + (locked ? " FOR UPDATE" : ""),
                (rs, row) -> new Invitation(
                        rs.getObject("invitation_id", UUID.class),
                        rs.getObject("tenant_id", UUID.class),
                        rs.getString("recipient_email_normalized"),
                        rs.getObject("recipient_identity_id", UUID.class),
                        rs.getString("status"),
                        rs.getTimestamp("expires_at").toInstant()), invitationId);
        return rows.stream().findFirst();
    }

    public void expirePending(UUID tenantId, String email) {
        jdbc.update("""
                UPDATE identity.tenant_invitations
                SET status='EXPIRED', row_version=row_version+1
                WHERE tenant_id=? AND recipient_email_normalized=?
                  AND status='PENDING' AND expires_at <= now()
                """, tenantId, email);
    }

    public void insertPending(UUID tenantId, String email, UUID recipientId,
                              UUID actorId, Instant expiresAt) {
        jdbc.update("""
                INSERT INTO identity.tenant_invitations
                  (tenant_id,recipient_email_normalized,recipient_identity_id,
                   invited_by_identity_id,expires_at)
                VALUES (?,?,?,?,?)
                ON CONFLICT (tenant_id,recipient_email_normalized)
                  WHERE status='PENDING' DO NOTHING
                """, tenantId, email, recipientId, actorId, Timestamp.from(expiresAt));
    }

    public void cancelPending(UUID tenantId, String email) {
        jdbc.update("""
                UPDATE identity.tenant_invitations
                SET status='CANCELLED', cancelled_at=now(), row_version=row_version+1
                WHERE tenant_id=? AND recipient_email_normalized=? AND status='PENDING'
                """, tenantId, email);
    }

    public void accept(UUID invitationId) {
        jdbc.update("""
                UPDATE identity.tenant_invitations
                SET status='ACCEPTED', accepted_at=now(), row_version=row_version+1
                WHERE invitation_id=? AND status='PENDING'
                """, invitationId);
    }
}
