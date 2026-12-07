-- LIV-152 | S02 API-047: Canonical repository full name, context consumption and append-only audit.

-- 1. Canonical repository_full_name on repository_connections and material config revision tracking.
ALTER TABLE repository.repository_connections
    ADD COLUMN repository_full_name VARCHAR(300);

ALTER TABLE repository.repository_connections
    ADD CONSTRAINT ck_repository_connections_full_name
        CHECK (repository_full_name IS NULL OR BTRIM(repository_full_name) <> '');

CREATE OR REPLACE FUNCTION repository.assign_repository_config_revision()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF TG_OP = 'UPDATE' THEN
        -- Tracked-branch trigger requests a new revision by setting config_revision to NULL.
        IF NEW.config_revision IS NOT NULL
           AND ROW(NEW.repository_connection_id, NEW.tenant_id, NEW.workspace_id, NEW.github_connection_id,
                   NEW.external_repo_id, NEW.repository_full_name, NEW.default_branch, NEW.status)
           IS NOT DISTINCT FROM
               ROW(OLD.repository_connection_id, OLD.tenant_id, OLD.workspace_id, OLD.github_connection_id,
                   OLD.external_repo_id, OLD.repository_full_name, OLD.default_branch, OLD.status) THEN
            NEW.config_revision := OLD.config_revision;
            RETURN NEW;
        END IF;
    END IF;

    NEW.config_revision := nextval('repository.source_configuration_revision_seq');
    RETURN NEW;
END;
$$;

-- 2. Support CONSUMED state + consumed_at on github_authorization_contexts without breaking V4 constraints.
ALTER TABLE repository.github_authorization_contexts
    ADD COLUMN consumed_at TIMESTAMPTZ;

DO $$
DECLARE
    constraint_name text;
BEGIN
    SELECT c.conname INTO constraint_name
    FROM pg_constraint c
    JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = ANY(c.conkey)
    WHERE c.conrelid = 'repository.github_authorization_contexts'::regclass
      AND c.contype = 'c'
      AND a.attname = 'status'
      AND pg_get_constraintdef(c.oid) LIKE '%EXCHANGING%';
    IF constraint_name IS NOT NULL THEN
        EXECUTE format('ALTER TABLE repository.github_authorization_contexts DROP CONSTRAINT %I', constraint_name);
    END IF;
END;
$$;

ALTER TABLE repository.github_authorization_contexts
    ADD CONSTRAINT ck_gh_authorization_context_status
        CHECK (status IN ('PENDING', 'EXCHANGING', 'AUTHORIZED', 'CONSUMED', 'FAILED', 'CANCELLED', 'EXPIRED'));

ALTER TABLE repository.github_authorization_contexts
    DROP CONSTRAINT ck_gh_authorization_context_payload;

ALTER TABLE repository.github_authorization_contexts
    ADD CONSTRAINT ck_gh_authorization_context_payload CHECK (
        (status IN ('PENDING', 'EXCHANGING') AND secret_payload IS NOT NULL AND github_user_id IS NULL
            AND token_expires_at IS NULL AND consumed_at IS NULL)
        OR (status = 'AUTHORIZED' AND secret_payload IS NOT NULL AND github_user_id IS NOT NULL
            AND github_user_id ~ '^[1-9][0-9]{0,18}$' AND token_expires_at IS NOT NULL
            AND expires_at <= token_expires_at AND consumed_at IS NULL)
        OR (status = 'CONSUMED' AND secret_payload IS NULL AND consumed_at IS NOT NULL)
        OR (status IN ('FAILED', 'CANCELLED', 'EXPIRED') AND secret_payload IS NULL AND consumed_at IS NULL)
    );

GRANT UPDATE (consumed_at) ON repository.github_authorization_contexts TO ld_s02_app;

-- 3. Append-only business audit for repository connection operations (D08).
CREATE TABLE repository.repository_connection_audits (
    audit_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    workspace_id UUID NOT NULL,
    actor_identity_id UUID NOT NULL,
    action VARCHAR(64) NOT NULL,
    github_connection_id UUID NOT NULL,
    repository_connection_id UUID NOT NULL,
    external_installation_ref VARCHAR(255) NOT NULL,
    external_repo_id VARCHAR(100) NOT NULL,
    outcome VARCHAR(16) NOT NULL,
    correlation_id VARCHAR(64) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),

    CONSTRAINT ck_repo_conn_audits_action
        CHECK (action = 'REPOSITORY_CONNECT'),

    CONSTRAINT ck_repo_conn_audits_installation
        CHECK (BTRIM(external_installation_ref) <> ''),

    CONSTRAINT ck_repo_conn_audits_repo
        CHECK (BTRIM(external_repo_id) <> ''),

    CONSTRAINT ck_repo_conn_audits_outcome
        CHECK (outcome IN ('CREATED', 'REUSED')),

    CONSTRAINT ck_repo_conn_audits_correlation
        CHECK (BTRIM(correlation_id) <> ''),

    CONSTRAINT fk_repo_conn_audits_github
        FOREIGN KEY (tenant_id, github_connection_id)
            REFERENCES repository.github_connections (tenant_id, github_connection_id)
            ON DELETE RESTRICT,

    CONSTRAINT fk_repo_conn_audits_repository
        FOREIGN KEY (tenant_id, repository_connection_id)
            REFERENCES repository.repository_connections (tenant_id, repository_connection_id)
            ON DELETE RESTRICT
);

CREATE INDEX idx_repo_conn_audits_scope_time
    ON repository.repository_connection_audits (tenant_id, workspace_id, repository_connection_id, occurred_at DESC);

ALTER TABLE repository.repository_connection_audits
    ENABLE ROW LEVEL SECURITY;

ALTER TABLE repository.repository_connection_audits
    FORCE ROW LEVEL SECURITY;

CREATE POLICY repo_conn_audits_tenant
    ON repository.repository_connection_audits
    FOR ALL TO ld_s02_app
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID);

-- Enforce append-only semantics at database privilege level: no UPDATE or DELETE for runtime role.
GRANT SELECT, INSERT ON repository.repository_connection_audits TO ld_s02_app;
