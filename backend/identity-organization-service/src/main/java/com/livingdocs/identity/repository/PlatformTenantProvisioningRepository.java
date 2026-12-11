package com.livingdocs.identity.repository;

import com.livingdocs.identity.service.PlatformTenantProvisioningService.Execution;
import com.livingdocs.identity.service.PlatformTenantProvisioningService.Outcome;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class PlatformTenantProvisioningRepository {
    private final JdbcTemplate jdbc;

    public Execution prepare(UUID requestId, UUID key, long version, String correlationId) {
        return jdbc.queryForObject("SELECT * FROM identity.prepare_http_tenant_provisioning(?, ?, ?, ?)",
                this::map, requestId, key, version, correlationId);
    }

    public Execution finish(UUID requestId, UUID membershipId) {
        return jdbc.queryForObject("SELECT * FROM identity.finish_http_tenant_provisioning(?, ?)",
                this::map, requestId, membershipId);
    }

    public void selectWriter() {
        jdbc.execute("SET LOCAL ROLE ld_s01_platform_provision_writer");
    }

    public void restoreRuntimeRole() {
        jdbc.execute("SET LOCAL ROLE NONE");
    }

    private Execution map(ResultSet row, int rowNumber) throws SQLException {
        var completed = row.getTimestamp("provisioned_at");
        return new Execution(Outcome.valueOf(row.getString("outcome")), row.getBoolean("first_application"),
                row.getObject("request_id", UUID.class), row.getObject("tenant_id", UUID.class),
                row.getString("tenant_name"), row.getObject("owner_identity_id", UUID.class),
                row.getObject("owner_membership_id", UUID.class), completed == null ? null : completed.toInstant());
    }
}
