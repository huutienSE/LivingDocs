package com.livingdocs.identity.repository;

import com.livingdocs.identity.dto.request.PlatformAdminAssignmentRequest;
import com.livingdocs.identity.dto.request.PlatformIdentityStatusRequest;
import com.livingdocs.identity.dto.request.PlatformTenantStatusRequest;
import com.livingdocs.identity.dto.response.PlatformAdminAuditEventView;
import com.livingdocs.identity.dto.response.PlatformIdentityView;
import com.livingdocs.identity.dto.response.PlatformOverviewView;
import com.livingdocs.identity.dto.response.PlatformTenantView;
import com.livingdocs.identity.mapper.PlatformAdministrationMapper;
import com.livingdocs.identity.service.PlatformAdministrationService.AuditQuery;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PlatformAdministrationRepository {
    private final JdbcTemplate jdbc;

    public PlatformAdministrationRepository(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.jdbc.setQueryTimeout(5);
    }

    public PlatformOverviewView overview(long epoch) {
        return jdbc.queryForObject("SELECT * FROM identity.platform_overview(?)",
                PlatformAdministrationMapper::overview, epoch);
    }

    public List<PlatformTenantView.Summary> tenants(long epoch, String status, String prefix,
            Instant time, UUID id, int limit) {
        return jdbc.query("SELECT * FROM identity.platform_tenants(?,?,?,?,?,?)",
                PlatformAdministrationMapper::tenantSummary, epoch, status, prefix, timestamp(time), id, limit);
    }

    public Optional<PlatformTenantView> tenant(long epoch, UUID id) {
        return jdbc.query("SELECT * FROM identity.platform_tenant(?,?)",
                PlatformAdministrationMapper::tenant, epoch, id).stream().findFirst();
    }

    public PlatformTenantView.StatusResult tenantStatus(long epoch, UUID id, PlatformTenantStatusRequest request,
            String reason, String correlation) {
        return jdbc.queryForObject("SELECT * FROM identity.set_platform_tenant_status(?,?,?,?,?,?)",
                PlatformAdministrationMapper::tenantStatus, epoch, id, request.getStatus().name(),
                request.getExpectedAuthzRevision(), reason, correlation);
    }

    public List<PlatformIdentityView.Summary> identities(long epoch, String status, String email,
            Instant time, UUID id, int limit) {
        return jdbc.query("SELECT * FROM identity.platform_identities(?,?,?,?,?,?)",
                PlatformAdministrationMapper::identitySummary, epoch, status, email, timestamp(time), id, limit);
    }

    public Optional<PlatformIdentityView> identity(long epoch, UUID id) {
        return jdbc.query("SELECT * FROM identity.platform_identity(?,?)",
                PlatformAdministrationMapper::identity, epoch, id).stream().findFirst();
    }

    public PlatformIdentityView.StatusResult identityStatus(long epoch, UUID id, PlatformIdentityStatusRequest request,
            String reason, String correlation) {
        return jdbc.queryForObject("SELECT * FROM identity.set_platform_identity_status(?,?,?,?,?,?)",
                PlatformAdministrationMapper::identityStatus, epoch, id, request.getStatus().name(),
                request.getExpectedVersion(), reason, correlation);
    }

    public PlatformIdentityView.AssignmentResult adminAssignment(long epoch, UUID id,
            PlatformAdminAssignmentRequest request, String reason, String correlation) {
        return jdbc.queryForObject("SELECT * FROM identity.set_platform_admin_assignment(?,?,?,?,?,?)",
                PlatformAdministrationMapper::assignment, epoch, id, request.getAssigned(),
                request.getExpectedVersion(), reason, correlation);
    }

    public List<PlatformAdminAuditEventView> audit(long epoch, AuditQuery query, Instant from, Instant to,
            Instant time, Integer source, UUID id, int limit) {
        String kind = query.targetKind() == null ? null : query.targetKind().name();
        return jdbc.query("SELECT * FROM identity.platform_admin_audit(?,?,?,?,?,?,?,?,?,?,?)",
                PlatformAdministrationMapper::audit, epoch, query.action(), query.actorIdentityId(), kind,
                query.targetId(), timestamp(from), timestamp(to), timestamp(time), source, id, limit);
    }

    private static OffsetDateTime timestamp(Instant value) {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }
}
