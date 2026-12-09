-- LIV-124 foundation: narrow provider-identity directory for post-HMAC routing.
-- It contains no credential, payload, or authorization decision. Every returned
-- binding must be rechecked under its own tenant context before use.
CREATE TABLE repository.webhook_binding_directory (
    tenant_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    repository_connection_id uuid NOT NULL,
    external_installation_ref varchar(255) NOT NULL,
    external_repo_id varchar(100) NOT NULL,
    PRIMARY KEY (tenant_id, repository_connection_id),
    CONSTRAINT fk_webhook_directory_repository
        FOREIGN KEY (tenant_id, repository_connection_id)
        REFERENCES repository.repository_connections (tenant_id, repository_connection_id)
        ON DELETE CASCADE
);

CREATE INDEX idx_webhook_directory_provider
    ON repository.webhook_binding_directory
        (external_installation_ref, external_repo_id, tenant_id, repository_connection_id);

INSERT INTO repository.webhook_binding_directory
    (tenant_id, workspace_id, repository_connection_id, external_installation_ref, external_repo_id)
SELECT r.tenant_id, r.workspace_id, r.repository_connection_id,
       g.external_installation_ref, r.external_repo_id
FROM repository.repository_connections r
JOIN repository.github_connections g
  ON g.tenant_id = r.tenant_id AND g.github_connection_id = r.github_connection_id;

ALTER TABLE repository.webhook_binding_directory ENABLE ROW LEVEL SECURITY;
ALTER TABLE repository.webhook_binding_directory FORCE ROW LEVEL SECURITY;

-- The sole cross-tenant capability is reading provider IDs and binding IDs.
CREATE POLICY webhook_directory_lookup
    ON repository.webhook_binding_directory FOR SELECT TO ld_s02_app USING (true);
CREATE POLICY webhook_directory_insert
    ON repository.webhook_binding_directory FOR INSERT TO ld_s02_app
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);
CREATE POLICY webhook_directory_update
    ON repository.webhook_binding_directory FOR UPDATE TO ld_s02_app
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);
CREATE POLICY webhook_directory_delete
    ON repository.webhook_binding_directory FOR DELETE TO ld_s02_app
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

GRANT SELECT, INSERT, UPDATE, DELETE ON repository.webhook_binding_directory TO ld_s02_app;

CREATE FUNCTION repository.sync_webhook_directory_repository()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        DELETE FROM repository.webhook_binding_directory
        WHERE tenant_id = OLD.tenant_id
          AND repository_connection_id = OLD.repository_connection_id;
        RETURN NULL;
    END IF;

    IF TG_OP = 'UPDATE' AND
       ROW(NEW.tenant_id, NEW.workspace_id, NEW.repository_connection_id,
           NEW.github_connection_id, NEW.external_repo_id)
       IS NOT DISTINCT FROM
       ROW(OLD.tenant_id, OLD.workspace_id, OLD.repository_connection_id,
           OLD.github_connection_id, OLD.external_repo_id) THEN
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

CREATE TRIGGER sync_webhook_directory_repository
    AFTER INSERT OR UPDATE OR DELETE ON repository.repository_connections
    FOR EACH ROW EXECUTE FUNCTION repository.sync_webhook_directory_repository();

CREATE FUNCTION repository.sync_webhook_directory_installation()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.external_installation_ref IS DISTINCT FROM OLD.external_installation_ref THEN
        UPDATE repository.webhook_binding_directory d
        SET external_installation_ref = NEW.external_installation_ref
        FROM repository.repository_connections r
        WHERE r.tenant_id = NEW.tenant_id
          AND r.github_connection_id = NEW.github_connection_id
          AND d.tenant_id = r.tenant_id
          AND d.repository_connection_id = r.repository_connection_id;
    END IF;
    RETURN NULL;
END;
$$;

CREATE TRIGGER sync_webhook_directory_installation
    AFTER UPDATE ON repository.github_connections
    FOR EACH ROW EXECUTE FUNCTION repository.sync_webhook_directory_installation();
