CREATE TABLE identity.user_profiles (
    identity_id UUID PRIMARY KEY REFERENCES identity.identities(identity_id),
    display_name VARCHAR(120) NOT NULL
        CHECK (btrim(display_name) <> '' AND char_length(display_name) <= 120),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE identity.user_profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.user_profiles FORCE ROW LEVEL SECURITY;

CREATE POLICY user_profiles_own_read ON identity.user_profiles
    FOR SELECT TO ld_s01_app
    USING (
        identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
        AND EXISTS (
            SELECT 1 FROM identity.identities i
            WHERE i.identity_id = identity.user_profiles.identity_id AND i.status = 'ACTIVE'
        )
    );

CREATE POLICY user_profiles_own_insert ON identity.user_profiles
    FOR INSERT TO ld_s01_app
    WITH CHECK (
        identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
        AND EXISTS (
            SELECT 1 FROM identity.identities i
            WHERE i.identity_id = identity.user_profiles.identity_id AND i.status = 'ACTIVE'
        )
    );

CREATE POLICY user_profiles_own_update ON identity.user_profiles
    FOR UPDATE TO ld_s01_app
    USING (
        identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
        AND EXISTS (
            SELECT 1 FROM identity.identities i
            WHERE i.identity_id = identity.user_profiles.identity_id AND i.status = 'ACTIVE'
        )
    )
    WITH CHECK (
        identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
        AND EXISTS (
            SELECT 1 FROM identity.identities i
            WHERE i.identity_id = identity.user_profiles.identity_id AND i.status = 'ACTIVE'
        )
    );

GRANT SELECT ON identity.user_profiles TO ld_s01_app;
GRANT INSERT (identity_id, display_name) ON identity.user_profiles TO ld_s01_app;
GRANT UPDATE (display_name, updated_at) ON identity.user_profiles TO ld_s01_app;

CREATE TABLE identity.user_notification_preferences (
    identity_id UUID PRIMARY KEY REFERENCES identity.identities(identity_id),
    in_app_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    email_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    digest_frequency VARCHAR(16) NOT NULL DEFAULT 'IMMEDIATE'
        CHECK (digest_frequency IN ('IMMEDIATE', 'DAILY', 'WEEKLY', 'NONE')),
    drift_detected BOOLEAN NOT NULL DEFAULT TRUE,
    review_requested BOOLEAN NOT NULL DEFAULT TRUE,
    approval_decided BOOLEAN NOT NULL DEFAULT TRUE,
    invitation_received BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

ALTER TABLE identity.user_notification_preferences ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.user_notification_preferences FORCE ROW LEVEL SECURITY;

CREATE POLICY user_notification_preferences_own_read ON identity.user_notification_preferences
    FOR SELECT TO ld_s01_app
    USING (
        identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
        AND EXISTS (
            SELECT 1 FROM identity.identities i
            WHERE i.identity_id = identity.user_notification_preferences.identity_id AND i.status = 'ACTIVE'
        )
    );

CREATE POLICY user_notification_preferences_own_insert ON identity.user_notification_preferences
    FOR INSERT TO ld_s01_app
    WITH CHECK (
        identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
        AND EXISTS (
            SELECT 1 FROM identity.identities i
            WHERE i.identity_id = identity.user_notification_preferences.identity_id AND i.status = 'ACTIVE'
        )
    );

CREATE POLICY user_notification_preferences_own_update ON identity.user_notification_preferences
    FOR UPDATE TO ld_s01_app
    USING (
        identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
        AND EXISTS (
            SELECT 1 FROM identity.identities i
            WHERE i.identity_id = identity.user_notification_preferences.identity_id AND i.status = 'ACTIVE'
        )
    )
    WITH CHECK (
        identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
        AND EXISTS (
            SELECT 1 FROM identity.identities i
            WHERE i.identity_id = identity.user_notification_preferences.identity_id AND i.status = 'ACTIVE'
        )
    );

GRANT SELECT ON identity.user_notification_preferences TO ld_s01_app;
GRANT INSERT (
    identity_id, in_app_enabled, email_enabled, digest_frequency,
    drift_detected, review_requested, approval_decided, invitation_received
) ON identity.user_notification_preferences TO ld_s01_app;
GRANT UPDATE (
    in_app_enabled, email_enabled, digest_frequency,
    drift_detected, review_requested, approval_decided, invitation_received, updated_at
) ON identity.user_notification_preferences TO ld_s01_app;
