package com.livingdocs.identity.mapper;

import com.livingdocs.identity.dto.request.PlatformTenantStatusRequest.Status;
import com.livingdocs.identity.dto.response.PlatformAdminAuditEventView;
import com.livingdocs.identity.dto.response.PlatformIdentityView;
import com.livingdocs.identity.dto.response.PlatformOverviewView;
import com.livingdocs.identity.dto.response.PlatformTenantView;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

public final class PlatformAdministrationMapper {
    private PlatformAdministrationMapper() {}

    public static PlatformOverviewView overview(ResultSet rs, int row) throws SQLException {
        return new PlatformOverviewView(rs.getLong("active_tenants"), rs.getLong("suspended_tenants"),
                rs.getLong("active_identities"), rs.getLong("inactive_identities"), rs.getLong("effective_admins"),
                rs.getLong("pending_requests"), rs.getLong("approved_requests"), instant(rs, "as_of"));
    }

    public static PlatformTenantView.Summary tenantSummary(ResultSet rs, int row) throws SQLException {
        return new PlatformTenantView.Summary(uuid(rs, "tenant_id"), rs.getString("name"),
                Status.valueOf(rs.getString("status")), instant(rs, "created_at"));
    }

    public static PlatformTenantView tenant(ResultSet rs, int row) throws SQLException {
        return new PlatformTenantView(uuid(rs, "tenant_id"), rs.getString("name"), Status.valueOf(rs.getString("status")),
                instant(rs, "created_at"), rs.getLong("authz_revision"), rs.getLong("active_members"),
                rs.getLong("eligible_owners"));
    }

    public static PlatformTenantView.StatusResult tenantStatus(ResultSet rs, int row) throws SQLException {
        return new PlatformTenantView.StatusResult(uuid(rs, "tenant_id"), Status.valueOf(rs.getString("status")),
                rs.getLong("authz_revision"));
    }

    public static PlatformIdentityView.Summary identitySummary(ResultSet rs, int row) throws SQLException {
        return new PlatformIdentityView.Summary(uuid(rs, "identity_id"), rs.getString("email_masked"),
                PlatformIdentityView.Status.valueOf(rs.getString("status")), instant(rs, "created_at"));
    }

    public static PlatformIdentityView identity(ResultSet rs, int row) throws SQLException {
        return new PlatformIdentityView(uuid(rs, "identity_id"), rs.getString("email"),
                PlatformIdentityView.Status.valueOf(rs.getString("status")), instant(rs, "created_at"),
                instant(rs, "updated_at"), uuid(rs, "active_tenant_id"), rs.getBoolean("platform_admin_assigned"),
                rs.getLong("version"));
    }

    public static PlatformIdentityView.StatusResult identityStatus(ResultSet rs, int row) throws SQLException {
        return new PlatformIdentityView.StatusResult(uuid(rs, "identity_id"),
                PlatformIdentityView.Status.valueOf(rs.getString("status")), rs.getLong("version"));
    }

    public static PlatformIdentityView.AssignmentResult assignment(ResultSet rs, int row) throws SQLException {
        return new PlatformIdentityView.AssignmentResult(uuid(rs, "identity_id"), rs.getBoolean("platform_admin_assigned"),
                rs.getLong("version"), rs.getLong("platform_authz_revision"));
    }

    public static PlatformAdminAuditEventView audit(ResultSet rs, int row) throws SQLException {
        var source = rs.getInt("source") == 1 ? PlatformAdminAuditEventView.Source.PLATFORM_AUTHORITY
                : PlatformAdminAuditEventView.Source.PROVISIONING_REQUEST;
        return new PlatformAdminAuditEventView(uuid(rs, "audit_id"), source, uuid(rs, "actor_identity_id"),
                rs.getString("action"), PlatformAdminAuditEventView.TargetKind.valueOf(rs.getString("target_kind")),
                uuid(rs, "target_id"), instant(rs, "occurred_at"), rs.getString("correlation_id"),
                rs.getString("reason"), rs.getString("old_state"), rs.getString("new_state"));
    }

    private static UUID uuid(ResultSet row, String column) throws SQLException {
        return row.getObject(column, UUID.class);
    }

    private static Instant instant(ResultSet row, String column) throws SQLException {
        return row.getObject(column, OffsetDateTime.class).toInstant();
    }
}
