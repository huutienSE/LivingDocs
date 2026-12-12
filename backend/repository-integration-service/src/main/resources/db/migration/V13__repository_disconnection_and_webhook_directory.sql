-- LIV-158 | S02 API-050: Controlled repository disconnection, audit extension, and active-only webhook directory.
-- Schema owner: ld_s02_migrator
-- Runtime role: ld_s02_app

-- 1. Disconnection metadata on repository_connections (nullable, backward-compatible).
ALTER TABLE repository.repository_connections
    ADD COLUMN disconnected_at TIMESTAMPTZ,
    ADD COLUMN disconnect_reason VARCHAR(500);

ALTER TABLE repository.repository_connections
    ADD CONSTRAINT ck_repository_connections_disconnect_reason
        CHECK (disconnect_reason IS NULL OR BTRIM(disconnect_reason) <> '');

-- 2. Extend append-only repository_connection_audits for REPOSITORY_DISCONNECT without loosening existing actions.
ALTER TABLE repository.repository_connection_audits
    ADD COLUMN status_before VARCHAR(32),
    ADD COLUMN status_after VARCHAR(32),
    ADD COLUMN reason VARCHAR(500);

ALTER TABLE repository.repository_connection_audits
    DROP CONSTRAINT ck_repo_conn_audits_action,
    DROP CONSTRAINT ck_repo_conn_audits_outcome;

ALTER TABLE repository.repository_connection_audits
    ADD CONSTRAINT ck_repo_conn_audits_action CHECK (
        (action = 'REPOSITORY_CONNECT'
            AND before_refs IS NULL AND after_refs IS NULL
            AND config_revision_before IS NULL AND config_revision_after IS NULL
            AND status_before IS NULL AND status_after IS NULL AND reason IS NULL)
        OR
        (action = 'TRACKED_BRANCH_CONFIGURE'
            AND COALESCE(jsonb_typeof(before_refs) = 'array', false)
            AND COALESCE(jsonb_typeof(after_refs) = 'array', false)
            AND config_revision_before IS NOT NULL AND config_revision_after IS NOT NULL
            AND status_before IS NULL AND status_after IS NULL AND reason IS NULL)
        OR
        (action = 'REPOSITORY_DISCONNECT'
            AND before_refs IS NULL AND after_refs IS NULL
            AND config_revision_before IS NOT NULL AND config_revision_after IS NOT NULL
            AND status_before IN ('ACTIVE', 'INACTIVE', 'REAUTHORIZATION_REQUIRED')
            AND status_after = 'DISCONNECTED'
            AND (reason IS NULL OR BTRIM(reason) <> ''))
    ),
    ADD CONSTRAINT ck_repo_conn_audits_outcome CHECK (
        (action = 'REPOSITORY_CONNECT' AND outcome IN ('CREATED', 'REUSED'))
        OR (action = 'TRACKED_BRANCH_CONFIGURE' AND outcome = 'UPDATED')
        OR (action = 'REPOSITORY_DISCONNECT' AND outcome = 'DISCONNECTED')
    );

-- 3. Keep webhook_binding_directory active-only (V10 retained non-ACTIVE rows and broke multi-workspace fanout).
-- FORCE RLS applies to the table owner. Allow only this migration role to see and prune legacy rows.
CREATE POLICY webhook_directory_backfill_select
    ON repository.webhook_binding_directory FOR SELECT TO ld_s02_migrator
    USING (true);
CREATE POLICY webhook_directory_backfill_delete
    ON repository.webhook_binding_directory FOR DELETE TO ld_s02_migrator
    USING (EXISTS (
        SELECT 1 FROM repository.repository_connections r
        WHERE r.tenant_id = webhook_binding_directory.tenant_id
          AND r.repository_connection_id = webhook_binding_directory.repository_connection_id
          AND r.status <> 'ACTIVE'
    ));

DELETE FROM repository.webhook_binding_directory d
USING repository.repository_connections r
WHERE d.tenant_id = r.tenant_id
  AND d.repository_connection_id = r.repository_connection_id
  AND r.status <> 'ACTIVE';

DROP POLICY webhook_directory_backfill_delete ON repository.webhook_binding_directory;
DROP POLICY webhook_directory_backfill_select ON repository.webhook_binding_directory;

CREATE OR REPLACE FUNCTION repository.sync_webhook_directory_repository()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' OR NEW.status <> 'ACTIVE' THEN
        DELETE FROM repository.webhook_binding_directory
        WHERE tenant_id = COALESCE(OLD.tenant_id, NEW.tenant_id)
          AND repository_connection_id = COALESCE(OLD.repository_connection_id, NEW.repository_connection_id);
        RETURN NULL;
    END IF;

    IF TG_OP = 'UPDATE' AND
       ROW(NEW.tenant_id, NEW.workspace_id, NEW.repository_connection_id,
           NEW.github_connection_id, NEW.external_repo_id, NEW.status)
       IS NOT DISTINCT FROM
       ROW(OLD.tenant_id, OLD.workspace_id, OLD.repository_connection_id,
           OLD.github_connection_id, OLD.external_repo_id, OLD.status) THEN
        RETURN NULL;
    END IF;

    IF TG_OP = 'UPDATE' AND
       (OLD.tenant_id, OLD.repository_connection_id)
           IS DISTINCT FROM (NEW.tenant_id, NEW.repository_connection_id) THEN
        DELETE FROM repository.webhook_binding_directory
        WHERE tenant_id = OLD.tenant_id
          AND repository_connection_id = OLD.repository_connection_id;
    END IF;

    INSERT INTO repository.webhook_binding_directory
        (tenant_id, workspace_id, repository_connection_id, external_installation_ref, external_repo_id)
    SELECT NEW.tenant_id, NEW.workspace_id, NEW.repository_connection_id,
           g.external_installation_ref, NEW.external_repo_id
    FROM repository.github_connections g
    WHERE g.tenant_id = NEW.tenant_id AND g.github_connection_id = NEW.github_connection_id
    ON CONFLICT (tenant_id, repository_connection_id) DO UPDATE
    SET workspace_id = EXCLUDED.workspace_id,
        external_installation_ref = EXCLUDED.external_installation_ref,
        external_repo_id = EXCLUDED.external_repo_id;
    RETURN NULL;
END;
$$;
