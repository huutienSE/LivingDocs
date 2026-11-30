-- LIV-163: email-first invitations and scoped HTTP administration. V1-V7 remain immutable.
CREATE TABLE identity.tenant_invitations (
    invitation_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL REFERENCES identity.tenants(tenant_id),
    recipient_email_normalized VARCHAR(320) NOT NULL,
    recipient_identity_id UUID REFERENCES identity.identities(identity_id),
    invited_by_identity_id UUID NOT NULL REFERENCES identity.identities(identity_id),
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at TIMESTAMPTZ NOT NULL,
    accepted_at TIMESTAMPTZ,
    cancelled_at TIMESTAMPTZ,
    row_version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT ck_invitation_email CHECK (
        recipient_email_normalized = lower(btrim(recipient_email_normalized))
        AND recipient_email_normalized <> ''
    ),
    CONSTRAINT ck_invitation_status CHECK (status IN ('PENDING', 'ACCEPTED', 'CANCELLED', 'EXPIRED')),
    CONSTRAINT ck_invitation_terminal CHECK (
        (status = 'ACCEPTED' AND accepted_at IS NOT NULL AND cancelled_at IS NULL)
        OR (status = 'CANCELLED' AND cancelled_at IS NOT NULL AND accepted_at IS NULL)
        OR (status IN ('PENDING', 'EXPIRED') AND accepted_at IS NULL AND cancelled_at IS NULL)
    )
);
CREATE UNIQUE INDEX uq_pending_tenant_invitation_email
    ON identity.tenant_invitations(tenant_id, recipient_email_normalized)
    WHERE status = 'PENDING';
CREATE INDEX idx_tenant_invitation_recipient
    ON identity.tenant_invitations(recipient_identity_id, status, expires_at);

-- A key is bound to an actor, tenant and request hash, never to an arbitrary retry.
CREATE TABLE identity.authority_admin_operations (
    operation_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL REFERENCES identity.tenants(tenant_id),
    actor_identity_id UUID NOT NULL REFERENCES identity.identities(identity_id),
    request_sha256 CHAR(64) NOT NULL,
    result_workspace_id UUID NOT NULL,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
ALTER TABLE identity.tenant_invitations ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.authority_admin_operations ENABLE ROW LEVEL SECURITY;

-- The ordinary app login sees only its own invitation, even without a tenant
-- membership. Email must still match the current registered Identity.
CREATE POLICY invitation_recipient_read ON identity.tenant_invitations FOR SELECT TO ld_s01_app
    USING (current_user = 'ld_s01_app'
        AND recipient_identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
        AND recipient_email_normalized = (
            SELECT lower(btrim(i.email)) FROM identity.identities i
            WHERE i.identity_id = recipient_identity_id AND i.status = 'ACTIVE'));
CREATE POLICY invitation_writer_scope ON identity.tenant_invitations FOR ALL TO ld_s01_http_writer
    USING (current_user = 'ld_s01_http_writer'
        AND tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (current_user = 'ld_s01_http_writer'
        AND tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);
CREATE POLICY admin_operation_scope ON identity.authority_admin_operations FOR ALL TO ld_s01_http_writer
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::uuid);

GRANT SELECT ON identity.tenant_invitations TO ld_s01_app;
GRANT SELECT, INSERT, UPDATE (recipient_identity_id, status, accepted_at, cancelled_at, row_version)
    ON identity.tenant_invitations TO ld_s01_http_writer;
GRANT SELECT, INSERT ON identity.authority_admin_operations TO ld_s01_http_writer;
GRANT INSERT, UPDATE (status, ended_at, row_version)
    ON identity.tenant_memberships TO ld_s01_http_writer;
GRANT INSERT ON identity.workspaces TO ld_s01_http_writer;
GRANT INSERT, UPDATE (status, ended_at, row_version)
    ON identity.workspace_memberships TO ld_s01_http_writer;
GRANT INSERT, UPDATE (status, ended_at, row_version)
    ON identity.workspace_role_assignments TO ld_s01_http_writer;

-- The membership row is the optimistic concurrency token for a complete role set.
ALTER TABLE identity.workspace_memberships
    ADD COLUMN role_set_version BIGINT NOT NULL DEFAULT 0;
GRANT UPDATE (role_set_version) ON identity.workspace_memberships TO ld_s01_http_writer;

-- Reuse the existing audit/revision mechanism for every HTTP authority table.
-- CLI operator authentication and the legacy operator_identity_id remain intact.
CREATE OR REPLACE FUNCTION identity.record_authority_change() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE affected_tenant UUID; changed_id UUID; next_revision BIGINT; actor UUID;
        kind TEXT; ref TEXT;
BEGIN
    IF TG_OP = 'DELETE' THEN
        affected_tenant := OLD.tenant_id;
        changed_id := (to_jsonb(OLD) ->> CASE TG_TABLE_NAME
            WHEN 'tenant_invitations' THEN 'invitation_id'
            WHEN 'tenant_memberships' THEN 'membership_id'
            WHEN 'workspaces' THEN 'workspace_id'
            WHEN 'workspace_memberships' THEN 'workspace_membership_id'
            WHEN 'tenant_role_assignments' THEN 'assignment_id'
            WHEN 'workspace_role_assignments' THEN 'assignment_id'
            ELSE 'grant_id' END)::uuid;
    ELSE
        affected_tenant := NEW.tenant_id;
        changed_id := (to_jsonb(NEW) ->> CASE TG_TABLE_NAME
            WHEN 'tenant_invitations' THEN 'invitation_id'
            WHEN 'tenant_memberships' THEN 'membership_id'
            WHEN 'workspaces' THEN 'workspace_id'
            WHEN 'workspace_memberships' THEN 'workspace_membership_id'
            WHEN 'tenant_role_assignments' THEN 'assignment_id'
            WHEN 'workspace_role_assignments' THEN 'assignment_id'
            ELSE 'grant_id' END)::uuid;
    END IF;
    actor := NULLIF(current_setting('app.actor_identity_id', true), '')::uuid;
    IF NOT (SELECT rolsuper FROM pg_roles WHERE rolname = session_user)
       AND pg_has_role(session_user, 'ld_s01_provisioner', 'member') THEN
        IF actor IS NULL OR NOT EXISTS
            (SELECT 1 FROM identity.operator_principals p WHERE p.db_login_name = session_user
             AND p.identity_id = actor AND p.status = 'ACTIVE') THEN
            RAISE EXCEPTION 'Authenticated operator actor required';
        END IF;
        kind := 'OPERATOR'; ref := session_user;
    ELSIF session_user = 'ld_s01_app' AND TG_TABLE_NAME IN
        ('repository_grants', 'tenant_invitations', 'tenant_memberships',
         'workspaces', 'workspace_memberships', 'workspace_role_assignments') THEN
        IF affected_tenant IS DISTINCT FROM NULLIF(current_setting('app.tenant_id', true), '')::uuid THEN
            RAISE EXCEPTION 'Scoped HTTP writer required';
        END IF;
        kind := NULLIF(current_setting('app.actor_kind', true), '');
        ref := NULLIF(current_setting('app.actor_ref', true), '');
        IF kind = 'USER' THEN
            IF actor IS NULL OR ref IS DISTINCT FROM actor::text OR NOT EXISTS
                (SELECT 1 FROM identity.identities i WHERE i.identity_id = actor AND i.status = 'ACTIVE') THEN
                RAISE EXCEPTION 'Authenticated HTTP actor required';
            END IF;
        ELSE
            RAISE EXCEPTION 'HTTP actor kind required';
        END IF;
    ELSE
        kind := 'DBA'; ref := session_user;
    END IF;
    UPDATE identity.tenants SET authz_revision = authz_revision + 1
        WHERE tenant_id = affected_tenant RETURNING authz_revision INTO next_revision;
    INSERT INTO identity.authorization_audit
        (tenant_id, authz_revision, actor_identity_id, db_actor_name, action,
         target_table, target_id, reason, actor_kind, actor_ref)
    VALUES (affected_tenant, next_revision, actor, session_user, TG_OP,
            TG_TABLE_NAME, changed_id, NULLIF(current_setting('app.change_reason', true), ''), kind, ref);
    RETURN NULL;
END $$;
CREATE TRIGGER audit_tenant_invitation AFTER INSERT OR UPDATE OR DELETE
    ON identity.tenant_invitations FOR EACH ROW EXECUTE FUNCTION identity.record_authority_change();
