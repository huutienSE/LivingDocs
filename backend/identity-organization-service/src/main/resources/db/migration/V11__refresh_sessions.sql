-- LIV-187 PR-B: identity-global browser sessions. Only digests, never bearer secrets, are persisted.
CREATE TABLE identity.refresh_sessions (
    session_id UUID PRIMARY KEY,
    identity_id UUID NOT NULL REFERENCES identity.identities(identity_id),
    current_token_hash CHAR(64) NOT NULL UNIQUE,
    csrf_hash CHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    last_used_at TIMESTAMPTZ NOT NULL,
    absolute_expires_at TIMESTAMPTZ NOT NULL,
    idle_expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    rotation_count BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_refresh_session_lifetime CHECK (created_at < absolute_expires_at AND idle_expires_at <= absolute_expires_at),
    CONSTRAINT ck_refresh_session_rotation CHECK (rotation_count >= 0)
);

CREATE INDEX idx_refresh_sessions_identity ON identity.refresh_sessions(identity_id, created_at DESC);
CREATE INDEX idx_refresh_sessions_cleanup ON identity.refresh_sessions(absolute_expires_at);

CREATE TABLE identity.refresh_token_history (
    token_hash CHAR(64) PRIMARY KEY,
    session_id UUID NOT NULL REFERENCES identity.refresh_sessions(session_id) ON DELETE CASCADE,
    spent_at TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_refresh_history_session ON identity.refresh_token_history(session_id);

-- These rows have no tenant scope. RLS limits access to the S01 application role;
-- the service must still prove token possession and Identity ACTIVE on each operation.
ALTER TABLE identity.refresh_sessions ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.refresh_token_history ENABLE ROW LEVEL SECURITY;
CREATE POLICY refresh_session_app ON identity.refresh_sessions FOR ALL TO ld_s01_app
    USING (current_user = 'ld_s01_app') WITH CHECK (current_user = 'ld_s01_app');
CREATE POLICY refresh_history_app ON identity.refresh_token_history FOR ALL TO ld_s01_app
    USING (current_user = 'ld_s01_app') WITH CHECK (current_user = 'ld_s01_app');
GRANT SELECT, INSERT, UPDATE, DELETE ON identity.refresh_sessions TO ld_s01_app;
GRANT SELECT, INSERT, DELETE ON identity.refresh_token_history TO ld_s01_app;
