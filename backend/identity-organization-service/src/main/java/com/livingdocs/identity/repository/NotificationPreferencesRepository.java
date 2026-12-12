package com.livingdocs.identity.repository;

import com.livingdocs.identity.dto.request.NotificationPreferencesPatchRequest;
import com.livingdocs.identity.dto.response.NotificationPreferencesEventsResponse;
import com.livingdocs.identity.dto.response.NotificationPreferencesResponse;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class NotificationPreferencesRepository {
    private static final RowMapper<NotificationPreferencesResponse> ROW_MAPPER = (rs, row) ->
            new NotificationPreferencesResponse(rs.getBoolean("in_app_enabled"),
                    rs.getBoolean("email_enabled"), rs.getString("digest_frequency"),
                    new NotificationPreferencesEventsResponse(
                            rs.getBoolean("drift_detected"), rs.getBoolean("review_requested"),
                            rs.getBoolean("approval_decided"), rs.getBoolean("invitation_received")));

    private final JdbcTemplate jdbc;

    public Optional<NotificationPreferencesResponse> find(UUID identityId) {
        List<NotificationPreferencesResponse> rows = jdbc.query("""
                SELECT in_app_enabled, email_enabled, digest_frequency,
                       drift_detected, review_requested, approval_decided, invitation_received
                FROM identity.user_notification_preferences WHERE identity_id = ?
                """, ROW_MAPPER, identityId);
        return rows.stream().findFirst();
    }

    public NotificationPreferencesResponse upsert(
            UUID identityId, NotificationPreferencesPatchRequest patch) {
        return jdbc.queryForObject("""
                INSERT INTO identity.user_notification_preferences AS current (
                    identity_id, in_app_enabled, email_enabled, digest_frequency,
                    drift_detected, review_requested, approval_decided, invitation_received
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (identity_id) DO UPDATE SET
                    in_app_enabled = CASE WHEN ? THEN EXCLUDED.in_app_enabled ELSE current.in_app_enabled END,
                    email_enabled = CASE WHEN ? THEN EXCLUDED.email_enabled ELSE current.email_enabled END,
                    digest_frequency = CASE WHEN ? THEN EXCLUDED.digest_frequency ELSE current.digest_frequency END,
                    drift_detected = CASE WHEN ? THEN EXCLUDED.drift_detected ELSE current.drift_detected END,
                    review_requested = CASE WHEN ? THEN EXCLUDED.review_requested ELSE current.review_requested END,
                    approval_decided = CASE WHEN ? THEN EXCLUDED.approval_decided ELSE current.approval_decided END,
                    invitation_received = CASE WHEN ? THEN EXCLUDED.invitation_received ELSE current.invitation_received END,
                    updated_at = CURRENT_TIMESTAMP
                RETURNING in_app_enabled, email_enabled, digest_frequency,
                          drift_detected, review_requested, approval_decided, invitation_received
                """, ROW_MAPPER,
                identityId,
                valueOrDefault(patch.isInAppEnabledProvided(), patch.isInAppEnabled(), true),
                valueOrDefault(patch.isEmailEnabledProvided(), patch.isEmailEnabled(), true),
                patch.isDigestFrequencyProvided() ? patch.getDigestFrequency() : "IMMEDIATE",
                valueOrDefault(patch.isDriftDetectedProvided(), patch.isDriftDetected(), true),
                valueOrDefault(patch.isReviewRequestedProvided(), patch.isReviewRequested(), true),
                valueOrDefault(patch.isApprovalDecidedProvided(), patch.isApprovalDecided(), true),
                valueOrDefault(patch.isInvitationReceivedProvided(), patch.isInvitationReceived(), true),
                patch.isInAppEnabledProvided(), patch.isEmailEnabledProvided(), patch.isDigestFrequencyProvided(),
                patch.isDriftDetectedProvided(), patch.isReviewRequestedProvided(),
                patch.isApprovalDecidedProvided(), patch.isInvitationReceivedProvided());
    }

    private boolean valueOrDefault(boolean provided, boolean value, boolean defaultValue) {
        return provided ? value : defaultValue;
    }
}
