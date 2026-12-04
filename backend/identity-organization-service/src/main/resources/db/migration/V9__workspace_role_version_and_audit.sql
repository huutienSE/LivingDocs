-- LIV-163: upgrade databases that already applied V8 without rewriting its checksum.
-- Handle a fresh installation before the optional CLI provisioner role exists.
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
       AND EXISTS (SELECT 1 FROM pg_roles r WHERE r.rolname = 'ld_s01_provisioner'
                   AND pg_has_role(session_user, r.oid, 'member')) THEN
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

-- Both named CLI operators and HTTP writes advance the same role-set token.
-- SECURITY INVOKER retains the caller's existing narrow privileges and RLS.
CREATE FUNCTION identity.bump_workspace_role_set_version() RETURNS trigger
LANGUAGE plpgsql SECURITY INVOKER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE affected_tenant UUID; affected_workspace UUID; affected_member UUID;
BEGIN
    IF TG_OP = 'DELETE' THEN
        affected_tenant := OLD.tenant_id;
        affected_workspace := OLD.workspace_id;
        affected_member := OLD.workspace_membership_id;
    ELSE
        affected_tenant := NEW.tenant_id;
        affected_workspace := NEW.workspace_id;
        affected_member := NEW.workspace_membership_id;
    END IF;
    UPDATE identity.workspace_memberships
       SET role_set_version = role_set_version + 1,
           row_version = row_version + 1
     WHERE tenant_id = affected_tenant AND workspace_id = affected_workspace
       AND workspace_membership_id = affected_member;
    RETURN NULL;
END $$;
CREATE TRIGGER bump_workspace_role_set_version
    AFTER INSERT OR UPDATE OF status OR DELETE ON identity.workspace_role_assignments
    FOR EACH ROW EXECUTE FUNCTION identity.bump_workspace_role_set_version();
