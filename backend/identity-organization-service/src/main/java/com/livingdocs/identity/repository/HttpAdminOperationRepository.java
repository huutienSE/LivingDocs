package com.livingdocs.identity.repository;

import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class HttpAdminOperationRepository {
    private final JdbcTemplate jdbc;

    public record Applied(UUID tenantId, UUID actorId, String requestHash, UUID workspaceId) {}

    public boolean claim(UUID key, UUID tenantId, UUID actorId, String requestHash, UUID workspaceId) {
        return jdbc.update("""
                INSERT INTO identity.authority_admin_operations
                    (operation_id,tenant_id,actor_identity_id,request_sha256,result_workspace_id)
                VALUES (?,?,?,?,?) ON CONFLICT (operation_id) DO NOTHING
                """, key, tenantId, actorId, requestHash, workspaceId) == 1;
    }

    public Optional<Applied> find(UUID key) {
        return jdbc.query("""
                SELECT tenant_id, actor_identity_id, request_sha256, result_workspace_id
                FROM identity.authority_admin_operations WHERE operation_id=?
                """, (rs, row) -> new Applied(
                rs.getObject("tenant_id", UUID.class), rs.getObject("actor_identity_id", UUID.class),
                rs.getString("request_sha256"), rs.getObject("result_workspace_id", UUID.class)), key)
                .stream().findFirst();
    }
}
