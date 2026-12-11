-- LIV-160/161: configuration changes must not invalidate a VERIFIED binding grant.
-- V5 tied binding_revision to config_revision; tracked-branch triggers advance the latter.
CREATE OR REPLACE FUNCTION repository.assign_repository_binding_revision()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        NEW.binding_revision := nextval('repository.source_configuration_revision_seq');
    ELSIF NEW.binding_revision IS NULL
       OR ROW(NEW.repository_connection_id, NEW.tenant_id, NEW.workspace_id,
              NEW.github_connection_id, NEW.external_repo_id, NEW.status)
          IS DISTINCT FROM
          ROW(OLD.repository_connection_id, OLD.tenant_id, OLD.workspace_id,
              OLD.github_connection_id, OLD.external_repo_id, OLD.status) THEN
        NEW.binding_revision := nextval('repository.source_configuration_revision_seq');
    ELSE
        NEW.binding_revision := OLD.binding_revision;
        NEW.binding_parent_revision := OLD.binding_parent_revision;
        RETURN NEW;
    END IF;

    SELECT config_revision INTO STRICT NEW.binding_parent_revision
    FROM repository.github_connections
    WHERE tenant_id = NEW.tenant_id AND github_connection_id = NEW.github_connection_id;
    RETURN NEW;
END;
$$;

-- Reuse the append-only, tenant-scoped API-047 audit instead of creating a second audit subsystem.
ALTER TABLE repository.repository_connection_audits
    ADD COLUMN before_refs jsonb,
    ADD COLUMN after_refs jsonb,
    ADD COLUMN config_revision_before varchar(255),
    ADD COLUMN config_revision_after varchar(255);

ALTER TABLE repository.repository_connection_audits
    DROP CONSTRAINT ck_repo_conn_audits_action,
    DROP CONSTRAINT ck_repo_conn_audits_outcome;

ALTER TABLE repository.repository_connection_audits
    ADD CONSTRAINT ck_repo_conn_audits_action CHECK (
        (action = 'REPOSITORY_CONNECT' AND before_refs IS NULL AND after_refs IS NULL
            AND config_revision_before IS NULL AND config_revision_after IS NULL)
        OR
        (action = 'TRACKED_BRANCH_CONFIGURE'
            AND COALESCE(jsonb_typeof(before_refs) = 'array', false)
            AND COALESCE(jsonb_typeof(after_refs) = 'array', false)
            AND config_revision_before IS NOT NULL AND config_revision_after IS NOT NULL)
    ),
    ADD CONSTRAINT ck_repo_conn_audits_outcome CHECK (
        (action = 'REPOSITORY_CONNECT' AND outcome IN ('CREATED', 'REUSED'))
        OR (action = 'TRACKED_BRANCH_CONFIGURE' AND outcome = 'UPDATED')
    );
