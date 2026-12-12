package com.livingdocs.identity.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class UserProfileRepository {
    private final JdbcTemplate jdbc;

    public Optional<String> findDisplayName(UUID identityId) {
        List<String> names = jdbc.queryForList("""
                SELECT display_name FROM identity.user_profiles WHERE identity_id = ?
                """, String.class, identityId);
        return names.stream().findFirst();
    }

    public String upsertDisplayName(UUID identityId, String displayName) {
        return jdbc.queryForObject("""
                INSERT INTO identity.user_profiles(identity_id, display_name)
                VALUES (?, ?)
                ON CONFLICT (identity_id) DO UPDATE
                SET display_name = EXCLUDED.display_name,
                    updated_at = CURRENT_TIMESTAMP
                RETURNING display_name
                """, String.class, identityId, displayName);
    }
}
