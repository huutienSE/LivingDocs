-- LIV-139: identity-global OAuth records. No tenant membership or implicit role assignment.
CREATE TABLE identity.external_identities (
    id UUID PRIMARY KEY,
    identity_id UUID NOT NULL REFERENCES identity.identities(identity_id),
    provider VARCHAR(64) NOT NULL,
    issuer VARCHAR(512) NOT NULL,
    subject VARCHAR(255) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    last_login_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_external_subject UNIQUE(provider, issuer, subject),
    CONSTRAINT ck_external_subject CHECK (btrim(subject) <> '' AND btrim(issuer) <> '')
);
CREATE INDEX external_identity_owner ON identity.external_identities(identity_id);
CREATE TABLE identity.oauth_contexts (
    id UUID PRIMARY KEY,
    state_hash VARCHAR(64) NOT NULL UNIQUE,
    browser_hash VARCHAR(64) NOT NULL,
    csrf_hash VARCHAR(64) NOT NULL,
    provider VARCHAR(64) NOT NULL,
    purpose VARCHAR(16) NOT NULL,
    status VARCHAR(24) NOT NULL,
    payload TEXT NOT NULL,
    actor_id UUID REFERENCES identity.identities(identity_id),
    session_id UUID REFERENCES identity.refresh_sessions(session_id),
    proof_hash VARCHAR(64),
    expires_at TIMESTAMPTZ NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_oauth_purpose CHECK (purpose IN ('LOGIN','LINK','REAUTH','PROOF')),
    CONSTRAINT ck_oauth_status CHECK (status IN ('PENDING','EXCHANGING','VERIFIED','PROVEN','CONSUMED','FAILED')),
    CONSTRAINT ck_oauth_actor CHECK (purpose='LOGIN' OR (actor_id IS NOT NULL AND session_id IS NOT NULL))
);
CREATE INDEX oauth_context_expiry ON identity.oauth_contexts(expires_at);
ALTER TABLE identity.external_identities ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.external_identities FORCE ROW LEVEL SECURITY;
ALTER TABLE identity.oauth_contexts ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.oauth_contexts FORCE ROW LEVEL SECURITY;
CREATE POLICY external_identity_app ON identity.external_identities TO ld_s01_app
    USING (current_user='ld_s01_app') WITH CHECK (current_user='ld_s01_app');
CREATE POLICY oauth_context_app ON identity.oauth_contexts TO ld_s01_app
    USING (current_user='ld_s01_app') WITH CHECK (current_user='ld_s01_app');
GRANT SELECT, INSERT, UPDATE ON identity.external_identities TO ld_s01_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON identity.oauth_contexts TO ld_s01_app;
