package com.livingdocs.identity.repository;

import com.livingdocs.identity.dto.response.AccessContextResponse.PlatformAuthority;
import com.livingdocs.identity.exception.AuthorityException;
import java.sql.SQLException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class PlatformAuthorityRepository {
    private final JdbcTemplate jdbc;

    public PlatformAuthority readOwn() {
        return jdbc.query("SELECT * FROM identity.read_own_platform_authority()", (rs, row) ->
                new PlatformAuthority(List.of((String[]) rs.getArray("roles").getArray()),
                        List.of((String[]) rs.getArray("permissions").getArray()), rs.getLong("revision")))
                .stream().findFirst().orElse(null);
    }

    public boolean lockProvisioningSubmitter() {
        try {
            return Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT identity.lock_provisioning_request_submitter()", Boolean.class));
        } catch (DataAccessException ex) {
            if (ex.getMostSpecificCause() instanceof SQLException sql && "P1910".equals(sql.getSQLState())) {
                throw new AuthorityException("IDENTITY_INACTIVE");
            }
            throw ex;
        }
    }
}
