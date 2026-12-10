-- LIV-194. All platform-wide projections and lifecycle writes use checked S01 functions.
ALTER TABLE identity.identities
    ADD COLUMN authn_version BIGINT NOT NULL DEFAULT 0 CHECK (authn_version >= 0),
    ADD COLUMN admin_version BIGINT NOT NULL DEFAULT 0 CHECK (admin_version >= 0);
REVOKE UPDATE, DELETE ON identity.identities FROM ld_s01_app;

INSERT INTO identity.permission_catalog(permission_code) VALUES
    ('PLATFORM_OVERVIEW_READ'), ('PLATFORM_TENANT_READ'), ('PLATFORM_TENANT_LIFECYCLE_MANAGE'),
    ('PLATFORM_IDENTITY_READ'), ('PLATFORM_IDENTITY_LIFECYCLE_MANAGE'), ('PLATFORM_ADMIN_MANAGE'),
    ('PLATFORM_AUDIT_READ');
INSERT INTO identity.role_permissions(role_code, permission_code)
SELECT 'PLATFORM_ADMIN', permission_code FROM identity.permission_catalog
WHERE permission_code IN ('PLATFORM_OVERVIEW_READ', 'PLATFORM_TENANT_READ', 'PLATFORM_TENANT_LIFECYCLE_MANAGE',
    'PLATFORM_IDENTITY_READ', 'PLATFORM_IDENTITY_LIFECYCLE_MANAGE', 'PLATFORM_ADMIN_MANAGE', 'PLATFORM_AUDIT_READ');

ALTER TABLE identity.platform_authorization_audit
    ADD COLUMN target_tenant_id UUID,
    ADD COLUMN correlation_id VARCHAR(128),
    ADD COLUMN old_state VARCHAR(32),
    ADD COLUMN new_state VARCHAR(32),
    DROP CONSTRAINT ck_platform_audit_target,
    ADD CONSTRAINT ck_platform_audit_target CHECK (
        (target_identity_id IS NOT NULL AND target_tenant_id IS NULL)
        OR (target_identity_id IS NULL AND target_tenant_id IS NOT NULL
            AND action IN ('TENANT_SUSPENDED','TENANT_REACTIVATED'))
        OR (target_identity_id IS NULL AND target_tenant_id IS NULL
            AND action = 'PLATFORM_PERMISSION_CATALOG_CHANGED' AND actor_identity_id IS NULL)
    );

CREATE INDEX idx_platform_admin_tenant_page ON identity.tenants (create_at DESC, tenant_id DESC);
CREATE INDEX idx_platform_admin_identity_page ON identity.identities (created_at DESC, identity_id DESC);
CREATE INDEX idx_platform_admin_audit_page ON identity.platform_authorization_audit (occurred_at DESC, audit_id DESC);
CREATE INDEX idx_platform_admin_provision_audit_page
    ON identity.tenant_provisioning_request_audit (occurred_at DESC, audit_id DESC)
    WHERE action IN ('REQUEST_DECIDED','TENANT_PROVISIONED','APPROVAL_INVALIDATED');

CREATE POLICY admin_overview_provisioning_request ON identity.tenant_provisioning_requests
    FOR SELECT TO CURRENT_USER USING (session_user = 'ld_s01_app'
        AND status IN ('PENDING','APPROVED')
        AND identity.has_platform_provisioning_permission('PLATFORM_OVERVIEW_READ'));
CREATE POLICY admin_read_provisioning_audit ON identity.tenant_provisioning_request_audit
    FOR SELECT TO CURRENT_USER USING (session_user = 'ld_s01_app'
        AND action IN ('REQUEST_DECIDED','TENANT_PROVISIONED','APPROVAL_INVALIDATED')
        AND identity.has_platform_provisioning_permission('PLATFORM_AUDIT_READ'));
CREATE FUNCTION identity.require_platform_administration(permission TEXT, epoch BIGINT) RETURNS UUID
LANGUAGE plpgsql STABLE SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE actor UUID := NULLIF(current_setting('app.identity_id', true), '')::uuid;
BEGIN
    IF session_user <> 'ld_s01_app' OR NOT identity.has_platform_provisioning_permission(permission) THEN
        RAISE EXCEPTION 'Platform permission required' USING ERRCODE = 'P1941';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM identity.identities WHERE identity_id=actor AND authn_version=epoch) THEN
        RAISE EXCEPTION 'Access token is no longer current' USING ERRCODE = 'P1949';
    END IF;
    RETURN actor;
END $$;
REVOKE ALL ON FUNCTION identity.require_platform_administration(TEXT, BIGINT) FROM PUBLIC;

-- PR2 and PR3 also lock Identity rows in UUID order, followed by assignment and catalog rows.
CREATE FUNCTION identity.lock_platform_administration(permission TEXT, epoch BIGINT, target_identity UUID)
RETURNS UUID LANGUAGE plpgsql SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE actor UUID := identity.require_platform_administration(permission, epoch);
BEGIN
    PERFORM 1 FROM identity.identities WHERE identity_id IN (actor,target_identity)
        ORDER BY identity_id FOR UPDATE;
    PERFORM identity.require_platform_administration(permission, epoch);
    PERFORM 1 FROM identity.platform_role_assignments a
    JOIN identity.role_permissions p USING (role_code)
    WHERE a.identity_id=actor AND a.status='ACTIVE' AND p.permission_code=permission
    ORDER BY a.assignment_id FOR SHARE OF a,p;
    IF NOT FOUND THEN RAISE EXCEPTION 'Platform permission required' USING ERRCODE='P1941'; END IF;
    RETURN actor;
END $$;
REVOKE ALL ON FUNCTION identity.lock_platform_administration(TEXT, BIGINT, UUID) FROM PUBLIC;

CREATE FUNCTION identity.lock_session_identity(subject UUID) RETURNS BIGINT
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
    SELECT authn_version FROM identity.identities
    WHERE session_user='ld_s01_app' AND identity_id=subject AND status='ACTIVE' FOR UPDATE
$$;
REVOKE ALL ON FUNCTION identity.lock_session_identity(UUID) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION identity.lock_session_identity(UUID) TO ld_s01_app;

-- Shared by API-021, API-015 and CLI membership inserts. Old mixed assignments remain intact.
CREATE FUNCTION identity.guard_active_membership_admission() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
BEGIN
    -- These are the existing HTTP and CLI admission principals. Schema maintenance
    -- still uses its existing privileges, including restoring pre-V17 history.
    IF session_user <> 'ld_s01_app' AND NOT EXISTS (
        SELECT 1 FROM pg_roles r WHERE r.rolname='ld_s01_provisioner'
            AND pg_has_role(session_user,r.oid,'MEMBER')
    ) THEN RETURN NEW; END IF;
    IF NEW.status <> 'ACTIVE' OR (TG_OP='UPDATE' AND OLD.status='ACTIVE'
        AND (OLD.tenant_id,OLD.identity_id) IS NOT DISTINCT FROM (NEW.tenant_id,NEW.identity_id)) THEN
        RETURN NEW;
    END IF;
    PERFORM 1 FROM identity.identities WHERE identity_id=NEW.identity_id AND status='ACTIVE' FOR UPDATE;
    IF NOT FOUND OR EXISTS (SELECT 1 FROM identity.platform_role_assignments a
        WHERE a.identity_id=NEW.identity_id AND a.role_code='PLATFORM_ADMIN' AND a.status='ACTIVE') THEN
        RAISE EXCEPTION 'Identity is not eligible for Tenant Membership' USING ERRCODE='P1947';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM identity.tenants t WHERE t.tenant_id=NEW.tenant_id AND t.status='ACTIVE') THEN
        RAISE EXCEPTION 'Tenant is not available for membership admission' USING ERRCODE='P1947';
    END IF;
    RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION identity.guard_active_membership_admission() FROM PUBLIC;
CREATE TRIGGER guard_active_membership_admission BEFORE INSERT OR UPDATE OF status,identity_id,tenant_id
ON identity.tenant_memberships FOR EACH ROW EXECUTE FUNCTION identity.guard_active_membership_admission();

CREATE FUNCTION identity.supports_platform_login(credential TEXT) RETURNS BOOLEAN
LANGUAGE sql IMMUTABLE STRICT SET search_path = pg_catalog, pg_temp AS $$
    SELECT credential ~ '^[$]2[aby][$][0-9]{2}[$][./A-Za-z0-9]{53}$'
$$;
REVOKE ALL ON FUNCTION identity.supports_platform_login(TEXT) FROM PUBLIC;

CREATE FUNCTION identity.platform_overview(epoch BIGINT)
RETURNS TABLE(active_tenants BIGINT, suspended_tenants BIGINT, active_identities BIGINT,
    inactive_identities BIGINT, effective_admins BIGINT, pending_requests BIGINT,
    approved_requests BIGINT, as_of TIMESTAMPTZ)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
BEGIN
    PERFORM identity.require_platform_administration('PLATFORM_OVERVIEW_READ', epoch);
    RETURN QUERY SELECT
        (SELECT count(*) FROM identity.tenants WHERE status='ACTIVE'),
        (SELECT count(*) FROM identity.tenants WHERE status='SUSPENDED'),
        (SELECT count(*) FROM identity.identities WHERE status='ACTIVE'),
        (SELECT count(*) FROM identity.identities WHERE status<>'ACTIVE'),
        (SELECT count(*) FROM identity.platform_role_assignments a JOIN identity.identities i USING(identity_id)
            WHERE a.role_code='PLATFORM_ADMIN' AND a.status='ACTIVE' AND i.status='ACTIVE'
                AND identity.supports_platform_login(i.password_hash)),
        (SELECT count(*) FROM identity.tenant_provisioning_requests WHERE status='PENDING'),
        (SELECT count(*) FROM identity.tenant_provisioning_requests WHERE status='APPROVED'),
        statement_timestamp();
END $$;

CREATE FUNCTION identity.platform_tenants(epoch BIGINT, filter_status TEXT, prefix TEXT,
    before_time TIMESTAMPTZ, before_id UUID, page_limit INT)
RETURNS TABLE(tenant_id UUID, name VARCHAR, status VARCHAR, created_at TIMESTAMPTZ)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
BEGIN
    PERFORM identity.require_platform_administration('PLATFORM_TENANT_READ', epoch);
    IF page_limit IS NULL OR page_limit NOT BETWEEN 1 AND 101 OR length(prefix)>100 THEN
        RAISE EXCEPTION 'Invalid tenant list parameters' USING ERRCODE='22023';
    END IF;
    RETURN QUERY SELECT t.tenant_id,t.name,t.status,t.create_at FROM identity.tenants t
    WHERE (filter_status IS NULL OR t.status=filter_status)
      AND (prefix IS NULL OR starts_with(lower(t.name),lower(prefix)))
      AND (before_time IS NULL OR (t.create_at,t.tenant_id)<(before_time,before_id))
    ORDER BY t.create_at DESC,t.tenant_id DESC LIMIT page_limit;
END $$;

CREATE FUNCTION identity.eligible_tenant_owners(target UUID, excluded_identity UUID, excluded_membership UUID)
RETURNS BIGINT LANGUAGE sql STABLE SET search_path = pg_catalog, identity, pg_temp AS $$
    SELECT count(*) FROM identity.tenant_role_assignments a
    JOIN identity.tenant_memberships m ON m.tenant_id=a.tenant_id AND m.membership_id=a.tenant_membership_id
    JOIN identity.identities i ON i.identity_id=m.identity_id
    WHERE a.tenant_id=target AND a.role_code='TENANT_OWNER'
        AND a.status='ACTIVE' AND m.status='ACTIVE' AND i.status='ACTIVE'
        AND m.identity_id IS DISTINCT FROM excluded_identity
        AND m.membership_id IS DISTINCT FROM excluded_membership
$$;
REVOKE ALL ON FUNCTION identity.eligible_tenant_owners(UUID, UUID, UUID) FROM PUBLIC;

CREATE FUNCTION identity.platform_tenant(epoch BIGINT, target UUID)
RETURNS TABLE(tenant_id UUID, name VARCHAR, status VARCHAR, created_at TIMESTAMPTZ,
    authz_revision BIGINT, active_members BIGINT, eligible_owners BIGINT)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
BEGIN
    PERFORM identity.require_platform_administration('PLATFORM_TENANT_READ', epoch);
    RETURN QUERY SELECT t.tenant_id,t.name,t.status,t.create_at,t.authz_revision,
        (SELECT count(*) FROM identity.tenant_memberships m WHERE m.tenant_id=target AND m.status='ACTIVE'),
        identity.eligible_tenant_owners(target,NULL,NULL)
    FROM identity.tenants t WHERE t.tenant_id=target;
END $$;

CREATE FUNCTION identity.platform_identities(epoch BIGINT, filter_status TEXT, exact_email TEXT,
    before_time TIMESTAMPTZ, before_id UUID, page_limit INT)
RETURNS TABLE(identity_id UUID, email_masked TEXT, status TEXT, created_at TIMESTAMPTZ)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
BEGIN
    PERFORM identity.require_platform_administration('PLATFORM_IDENTITY_READ', epoch);
    IF page_limit IS NULL OR page_limit NOT BETWEEN 1 AND 101 OR length(exact_email)>320 THEN
        RAISE EXCEPTION 'Invalid identity list parameters' USING ERRCODE='22023';
    END IF;
    RETURN QUERY SELECT i.identity_id, left(i.email,1)||'***@'||split_part(i.email,'@',2),
        CASE WHEN i.status IN ('ACTIVE','DISABLED') THEN i.status::text ELSE 'OTHER_INACTIVE' END,i.created_at
    FROM identity.identities i
    WHERE (filter_status IS NULL OR i.status=filter_status
        OR (filter_status='OTHER_INACTIVE' AND i.status NOT IN ('ACTIVE','DISABLED')))
      AND (exact_email IS NULL OR lower(btrim(i.email))=lower(btrim(exact_email)))
      AND (before_time IS NULL OR (i.created_at,i.identity_id)<(before_time,before_id))
    ORDER BY i.created_at DESC,i.identity_id DESC LIMIT page_limit;
END $$;

CREATE FUNCTION identity.platform_identity(epoch BIGINT, target UUID)
RETURNS TABLE(identity_id UUID, email VARCHAR, status TEXT, created_at TIMESTAMPTZ, updated_at TIMESTAMPTZ,
    active_tenant_id UUID, platform_admin_assigned BOOLEAN, version BIGINT)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
BEGIN
    PERFORM identity.require_platform_administration('PLATFORM_IDENTITY_READ', epoch);
    RETURN QUERY SELECT i.identity_id,i.email,
        CASE WHEN i.status IN ('ACTIVE','DISABLED') THEN i.status::text ELSE 'OTHER_INACTIVE' END,
        i.created_at,i.updated_at,
        (SELECT m.tenant_id FROM identity.tenant_memberships m WHERE m.identity_id=target AND m.status='ACTIVE'),
        EXISTS (SELECT 1 FROM identity.platform_role_assignments a WHERE a.identity_id=target
            AND a.role_code='PLATFORM_ADMIN' AND a.status='ACTIVE'),i.admin_version
    FROM identity.identities i WHERE i.identity_id=target;
END $$;

CREATE FUNCTION identity.platform_admin_audit(epoch BIGINT, filter_action TEXT, filter_actor UUID,
    filter_kind TEXT, filter_target UUID, range_from TIMESTAMPTZ, range_to TIMESTAMPTZ,
    before_time TIMESTAMPTZ, before_source INT, before_id UUID, page_limit INT)
RETURNS TABLE(audit_id UUID, source INT, actor_identity_id UUID, action TEXT, target_kind TEXT,
    target_id UUID, occurred_at TIMESTAMPTZ, correlation_id VARCHAR, reason TEXT, old_state TEXT, new_state TEXT)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
BEGIN
    PERFORM identity.require_platform_administration('PLATFORM_AUDIT_READ', epoch);
    IF range_from IS NULL OR range_to IS NULL OR range_from>=range_to
        OR range_to-range_from>interval '90 days' OR page_limit IS NULL OR page_limit NOT BETWEEN 1 AND 101 THEN
        RAISE EXCEPTION 'Invalid audit window' USING ERRCODE='22023';
    END IF;
    RETURN QUERY
    SELECT e.id,e.src,e.actor,e.event,e.kind,e.target,e.at,e.correlation,e.why,e.previous,e.next
    FROM (
        SELECT a.audit_id AS id,1 AS src,a.actor_identity_id AS actor,
            a.action::text AS event,
            CASE WHEN a.target_tenant_id IS NOT NULL THEN 'TENANT'
                WHEN a.target_identity_id IS NOT NULL THEN 'IDENTITY' ELSE 'CATALOG' END AS kind,
            coalesce(a.target_tenant_id,a.target_identity_id) AS target,a.occurred_at AS at,
            a.correlation_id AS correlation,a.reason AS why,a.old_state::text AS previous,a.new_state::text AS next
        FROM identity.platform_authorization_audit a
        WHERE a.occurred_at>=range_from AND a.occurred_at<=range_to
        UNION ALL
        SELECT a.audit_id,2,a.actor_identity_id,a.action::text,'PROVISIONING_REQUEST'::text,
            a.request_id,a.occurred_at,a.correlation_id,a.decision_reason::text,
            CASE WHEN a.action='REQUEST_DECIDED' THEN 'PENDING' ELSE 'APPROVED' END,a.status::text
        FROM identity.tenant_provisioning_request_audit a
        WHERE a.action IN ('REQUEST_DECIDED','TENANT_PROVISIONED','APPROVAL_INVALIDATED')
            AND a.occurred_at>=range_from AND a.occurred_at<=range_to
    ) e
    WHERE (filter_action IS NULL OR e.event=filter_action)
        AND (filter_actor IS NULL OR e.actor=filter_actor)
        AND (filter_kind IS NULL OR e.kind=filter_kind)
        AND (filter_target IS NULL OR e.target=filter_target)
        AND (before_time IS NULL OR (e.at,e.src,e.id)<(before_time,before_source,before_id))
    ORDER BY e.at DESC,e.src DESC,e.id DESC LIMIT page_limit;
END $$;

CREATE FUNCTION identity.validate_platform_admin_mutation(expected BIGINT, reason TEXT, correlation TEXT)
RETURNS void LANGUAGE plpgsql IMMUTABLE SET search_path = pg_catalog, identity, pg_temp AS $$
BEGIN
    IF expected IS NULL OR expected<0 OR reason IS NULL OR length(btrim(reason)) NOT BETWEEN 8 AND 500
        OR correlation IS NULL OR correlation !~ '^[A-Za-z0-9._:-]{1,128}$' THEN
        RAISE EXCEPTION 'Invalid administrative mutation' USING ERRCODE='22023';
    END IF;
END $$;
REVOKE ALL ON FUNCTION identity.validate_platform_admin_mutation(BIGINT, TEXT, TEXT) FROM PUBLIC;

-- Existing S01 authorization audit/revision hooks keep a scoped reference to the verified HTTP actor.
CREATE OR REPLACE FUNCTION identity.record_tenant_status_change() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE revision BIGINT; actor UUID; kind TEXT; ref TEXT;
BEGIN
    IF session_user='ld_s01_app' THEN
        actor := NULLIF(current_setting('app.identity_id',true),'')::uuid;
        IF actor IS NULL OR NOT identity.has_platform_provisioning_permission('PLATFORM_TENANT_LIFECYCLE_MANAGE') THEN
            RAISE EXCEPTION 'Platform Tenant lifecycle authority required' USING ERRCODE='P1941';
        END IF;
        kind := 'USER'; ref := actor::text;
    ELSE
        actor := NULLIF(current_setting('app.operator_identity_id',true),'')::uuid;
    END IF;
    UPDATE identity.tenants SET authz_revision=authz_revision+1
        WHERE tenant_id=NEW.tenant_id RETURNING authz_revision INTO revision;
    INSERT INTO identity.authorization_audit
        (tenant_id,authz_revision,actor_identity_id,db_actor_name,action,target_table,target_id,reason,actor_kind,actor_ref)
    VALUES (NEW.tenant_id,revision,actor,session_user,'STATUS_CHANGE','tenants',NEW.tenant_id,
        NULLIF(current_setting('app.change_reason',true),''),kind,ref);
    RETURN NEW;
END $$;

CREATE OR REPLACE FUNCTION identity.record_identity_status_change() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE tenant UUID; revision BIGINT; actor UUID; kind TEXT; ref TEXT;
BEGIN
    IF session_user='ld_s01_app' THEN
        actor := NULLIF(current_setting('app.identity_id',true),'')::uuid;
        IF actor IS NULL OR NOT identity.has_platform_provisioning_permission('PLATFORM_IDENTITY_LIFECYCLE_MANAGE') THEN
            RAISE EXCEPTION 'Platform Identity lifecycle authority required' USING ERRCODE='P1941';
        END IF;
        kind := 'USER'; ref := actor::text;
    ELSE
        actor := NULLIF(current_setting('app.operator_identity_id',true),'')::uuid;
    END IF;
    SELECT tenant_id INTO tenant FROM identity.tenant_memberships WHERE identity_id=NEW.identity_id AND status='ACTIVE';
    IF tenant IS NOT NULL THEN
        UPDATE identity.tenants SET authz_revision=authz_revision+1 WHERE tenant_id=tenant RETURNING authz_revision INTO revision;
        INSERT INTO identity.authorization_audit
            (tenant_id,authz_revision,actor_identity_id,db_actor_name,action,target_table,target_id,reason,actor_kind,actor_ref)
        VALUES (tenant,revision,actor,session_user,'STATUS_CHANGE','identities',NEW.identity_id,
            NULLIF(current_setting('app.change_reason',true),''),kind,ref);
    END IF;
    RETURN NEW;
END $$;

CREATE FUNCTION identity.set_platform_tenant_status(epoch BIGINT, target UUID, desired TEXT,
    expected BIGINT, reason TEXT, correlation TEXT)
RETURNS TABLE(tenant_id UUID, status VARCHAR, authz_revision BIGINT)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE actor UUID; previous identity.tenants%ROWTYPE; next_revision BIGINT;
BEGIN
    PERFORM identity.require_platform_administration('PLATFORM_TENANT_LIFECYCLE_MANAGE', epoch);
    PERFORM identity.validate_platform_admin_mutation(expected,reason,correlation);
    IF desired IS NULL OR desired NOT IN ('ACTIVE','SUSPENDED') THEN
        RAISE EXCEPTION 'Invalid tenant status' USING ERRCODE='22023';
    END IF;
    PERFORM pg_advisory_xact_lock(hashtextextended(target::text,163));
    actor := identity.lock_platform_administration('PLATFORM_TENANT_LIFECYCLE_MANAGE',epoch,NULL);
    SELECT t.* INTO previous FROM identity.tenants t WHERE t.tenant_id=target FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Tenant not found' USING ERRCODE='P1942'; END IF;
    IF previous.authz_revision<>expected THEN RAISE EXCEPTION 'Tenant version changed' USING ERRCODE='P1943'; END IF;
    IF previous.status=desired THEN
        RETURN QUERY SELECT target,previous.status,previous.authz_revision;
        RETURN;
    END IF;
    IF desired='ACTIVE' AND identity.eligible_tenant_owners(target,NULL,NULL)=0 THEN
        RAISE EXCEPTION 'At least one eligible Tenant Owner is required' USING ERRCODE='P1944';
    END IF;
    PERFORM set_config('app.actor_identity_id',actor::text,true),
        set_config('app.change_reason',btrim(reason),true);
    UPDATE identity.tenants t SET status=desired WHERE t.tenant_id=target;
    -- V3's status trigger owns the revision. Read it after that statement has finished.
    SELECT t.authz_revision INTO next_revision FROM identity.tenants t WHERE t.tenant_id=target;
    INSERT INTO identity.platform_authorization_audit
        (authz_revision,actor_identity_id,db_actor_name,action,target_tenant_id,reason,correlation_id,old_state,new_state)
    SELECT s.authz_revision,actor,session_user,
        CASE WHEN desired='ACTIVE' THEN 'TENANT_REACTIVATED' ELSE 'TENANT_SUSPENDED' END,
        target,btrim(reason),correlation,previous.status,desired FROM identity.platform_authority_state s;
    RETURN QUERY SELECT target,desired::varchar,next_revision;
END $$;

CREATE FUNCTION identity.set_platform_identity_status(epoch BIGINT, target UUID, desired TEXT,
    expected BIGINT, reason TEXT, correlation TEXT)
RETURNS TABLE(identity_id UUID, status VARCHAR, version BIGINT)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE actor UUID; tenant UUID; current_tenant UUID; previous identity.identities%ROWTYPE; at_time TIMESTAMPTZ;
BEGIN
    PERFORM identity.require_platform_administration('PLATFORM_IDENTITY_LIFECYCLE_MANAGE', epoch);
    PERFORM identity.validate_platform_admin_mutation(expected,reason,correlation);
    IF desired IS NULL OR desired NOT IN ('ACTIVE','DISABLED') THEN
        RAISE EXCEPTION 'Invalid Identity status' USING ERRCODE='22023';
    END IF;
    SELECT m.tenant_id INTO tenant FROM identity.tenant_memberships m WHERE m.identity_id=target AND m.status='ACTIVE';
    IF tenant IS NOT NULL THEN PERFORM pg_advisory_xact_lock(hashtextextended(tenant::text,163)); END IF;
    actor := identity.lock_platform_administration('PLATFORM_IDENTITY_LIFECYCLE_MANAGE',epoch,target);
    SELECT m.tenant_id INTO current_tenant FROM identity.tenant_memberships m
        WHERE m.identity_id=target AND m.status='ACTIVE';
    SELECT i.* INTO previous FROM identity.identities i WHERE i.identity_id=target;
    IF NOT FOUND THEN RAISE EXCEPTION 'Identity not found' USING ERRCODE='P1942'; END IF;
    IF current_tenant IS DISTINCT FROM tenant OR previous.admin_version<>expected THEN
        RAISE EXCEPTION 'Identity version or Tenant changed' USING ERRCODE='P1943';
    END IF;
    IF previous.status=desired THEN
        RETURN QUERY SELECT target,previous.status,previous.admin_version;
        RETURN;
    END IF;
    IF desired='DISABLED' THEN
        IF actor=target THEN RAISE EXCEPTION 'Self-disable is forbidden' USING ERRCODE='P1946'; END IF;
        IF EXISTS (SELECT 1 FROM identity.platform_role_assignments a
            WHERE a.identity_id=target AND a.role_code='PLATFORM_ADMIN' AND a.status='ACTIVE') THEN
            RAISE EXCEPTION 'Revoke active Platform Admin assignment first' USING ERRCODE='P1948';
        END IF;
        IF previous.status='ACTIVE' AND EXISTS (
            SELECT 1 FROM identity.tenant_memberships m JOIN identity.tenant_role_assignments a
              ON a.tenant_id=m.tenant_id AND a.tenant_membership_id=m.membership_id
            WHERE m.tenant_id=tenant AND m.identity_id=target AND m.status='ACTIVE'
                AND a.status='ACTIVE' AND a.role_code='TENANT_OWNER'
        ) AND identity.eligible_tenant_owners(tenant,target,NULL)=0 THEN
            RAISE EXCEPTION 'Cannot disable last eligible Tenant Owner' USING ERRCODE='P1944';
        END IF;
    ELSIF previous.status<>'DISABLED' THEN
        RAISE EXCEPTION 'Only an explicitly disabled Identity can be enabled' USING ERRCODE='P1947';
    END IF;
    PERFORM set_config('app.actor_identity_id',actor::text,true),
        set_config('app.change_reason',btrim(reason),true);
    at_time := clock_timestamp();
    UPDATE identity.identities i SET status=desired,admin_version=i.admin_version+1,updated_at=at_time,
        authn_version=i.authn_version+CASE WHEN desired='DISABLED' THEN 1 ELSE 0 END
        WHERE i.identity_id=target;
    IF desired='DISABLED' THEN
        UPDATE identity.refresh_sessions r SET revoked_at=at_time WHERE r.identity_id=target AND r.revoked_at IS NULL;
    END IF;
    INSERT INTO identity.platform_authorization_audit
        (authz_revision,actor_identity_id,db_actor_name,action,target_identity_id,reason,correlation_id,old_state,new_state)
    SELECT s.authz_revision,actor,session_user,
        CASE WHEN desired='ACTIVE' THEN 'IDENTITY_ENABLED' ELSE 'IDENTITY_DISABLED' END,
        target,btrim(reason),correlation,previous.status,desired FROM identity.platform_authority_state s;
    RETURN QUERY SELECT target,desired::varchar,previous.admin_version+1;
END $$;

-- Preserve V4 audit/revision semantics for bootstrap, operator and catalog history.
CREATE OR REPLACE FUNCTION identity.record_platform_authority_change() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE subject UUID; revision BIGINT; actor UUID; event TEXT := TG_TABLE_NAME || '_' || TG_OP;
        correlation TEXT; previous TEXT; next TEXT;
BEGIN
    subject := CASE WHEN TG_OP='DELETE' THEN OLD.identity_id ELSE NEW.identity_id END;
    actor := NULLIF(current_setting('app.actor_identity_id',true),'')::uuid;
    IF TG_TABLE_NAME='platform_role_assignments' AND session_user='ld_s01_app' THEN
        IF actor IS NULL OR actor IS DISTINCT FROM NULLIF(current_setting('app.identity_id',true),'')::uuid
            OR NOT identity.has_platform_provisioning_permission('PLATFORM_ADMIN_MANAGE') THEN
            RAISE EXCEPTION 'Platform administration actor required' USING ERRCODE='P1941';
        END IF;
        correlation := NULLIF(current_setting('app.platform_admin_correlation',true),'');
        previous := CASE WHEN TG_OP='UPDATE' THEN OLD.status ELSE 'UNASSIGNED' END;
        next := NEW.status;
        event := CASE WHEN next='ACTIVE' THEN 'PLATFORM_ADMIN_GRANTED' ELSE 'PLATFORM_ADMIN_REVOKED' END;
    END IF;
    UPDATE identity.platform_authority_state SET authz_revision=authz_revision+1
        WHERE singleton RETURNING authz_revision INTO revision;
    INSERT INTO identity.platform_authorization_audit
        (authz_revision,actor_identity_id,db_actor_name,action,target_identity_id,reason,correlation_id,old_state,new_state)
    VALUES (revision,actor,session_user,event,subject,
        COALESCE(NULLIF(current_setting('app.change_reason',true),''),'DBA-controlled authority change'),
        correlation,previous,next);
    RETURN NULL;
END $$;

CREATE FUNCTION identity.set_platform_admin_assignment(epoch BIGINT, target UUID, desired BOOLEAN,
    expected BIGINT, reason TEXT, correlation TEXT)
RETURNS TABLE(identity_id UUID, platform_admin_assigned BOOLEAN, version BIGINT, platform_authz_revision BIGINT)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE actor UUID; previous identity.identities%ROWTYPE; active_assignment UUID; revision BIGINT;
BEGIN
    PERFORM identity.validate_platform_admin_mutation(expected,reason,correlation);
    actor := identity.lock_platform_administration('PLATFORM_ADMIN_MANAGE',epoch,target);
    IF desired IS NULL THEN RAISE EXCEPTION 'Invalid assignment state' USING ERRCODE='22023'; END IF;
    SELECT i.* INTO previous FROM identity.identities i WHERE i.identity_id=target;
    IF NOT FOUND THEN RAISE EXCEPTION 'Identity not found' USING ERRCODE='P1942'; END IF;
    IF previous.admin_version<>expected THEN RAISE EXCEPTION 'Identity version changed' USING ERRCODE='P1943'; END IF;
    SELECT a.assignment_id INTO active_assignment FROM identity.platform_role_assignments a
        WHERE a.identity_id=target AND a.role_code='PLATFORM_ADMIN' AND a.status='ACTIVE' FOR UPDATE;
    SELECT s.authz_revision INTO revision FROM identity.platform_authority_state s WHERE s.singleton FOR UPDATE;
    IF (active_assignment IS NOT NULL)=desired THEN
        RETURN QUERY SELECT target,desired,previous.admin_version,revision;
        RETURN;
    END IF;
    IF desired THEN
        IF previous.status<>'ACTIVE' OR NOT coalesce(identity.supports_platform_login(previous.password_hash),false) OR EXISTS (
            SELECT 1 FROM identity.tenant_memberships m WHERE m.identity_id=target AND m.status='ACTIVE') THEN
            RAISE EXCEPTION 'Identity is not eligible for Platform Admin' USING ERRCODE='P1947';
        END IF;
    ELSE
        IF actor=target THEN RAISE EXCEPTION 'Self-revocation is forbidden' USING ERRCODE='P1946'; END IF;
        IF NOT EXISTS (SELECT 1 FROM identity.platform_role_assignments a JOIN identity.identities i USING(identity_id)
            WHERE a.identity_id<>target AND a.role_code='PLATFORM_ADMIN' AND a.status='ACTIVE'
                AND i.status='ACTIVE' AND identity.supports_platform_login(i.password_hash)) THEN
            RAISE EXCEPTION 'Cannot revoke last effective Platform Admin' USING ERRCODE='P1945';
        END IF;
    END IF;
    PERFORM set_config('app.actor_identity_id',actor::text,true),
        set_config('app.change_reason',btrim(reason),true),set_config('app.platform_admin_correlation',correlation,true);
    IF desired THEN
        INSERT INTO identity.platform_role_assignments(identity_id,role_code) VALUES(target,'PLATFORM_ADMIN');
    ELSE
        UPDATE identity.platform_role_assignments SET status='REVOKED',ended_at=clock_timestamp(),row_version=row_version+1
            WHERE assignment_id=active_assignment;
    END IF;
    UPDATE identity.identities i SET admin_version=i.admin_version+1 WHERE i.identity_id=target;
    SELECT s.authz_revision INTO revision FROM identity.platform_authority_state s WHERE s.singleton;
    RETURN QUERY SELECT target,desired,previous.admin_version+1,revision;
END $$;

REVOKE ALL ON FUNCTION identity.platform_overview(BIGINT),
    identity.platform_tenants(BIGINT,TEXT,TEXT,TIMESTAMPTZ,UUID,INT), identity.platform_tenant(BIGINT,UUID),
    identity.platform_identities(BIGINT,TEXT,TEXT,TIMESTAMPTZ,UUID,INT), identity.platform_identity(BIGINT,UUID),
    identity.platform_admin_audit(BIGINT,TEXT,UUID,TEXT,UUID,TIMESTAMPTZ,TIMESTAMPTZ,TIMESTAMPTZ,INT,UUID,INT),
    identity.set_platform_tenant_status(BIGINT,UUID,TEXT,BIGINT,TEXT,TEXT),
    identity.set_platform_identity_status(BIGINT,UUID,TEXT,BIGINT,TEXT,TEXT),
    identity.set_platform_admin_assignment(BIGINT,UUID,BOOLEAN,BIGINT,TEXT,TEXT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION identity.platform_overview(BIGINT),
    identity.platform_tenants(BIGINT,TEXT,TEXT,TIMESTAMPTZ,UUID,INT), identity.platform_tenant(BIGINT,UUID),
    identity.platform_identities(BIGINT,TEXT,TEXT,TIMESTAMPTZ,UUID,INT), identity.platform_identity(BIGINT,UUID),
    identity.platform_admin_audit(BIGINT,TEXT,UUID,TEXT,UUID,TIMESTAMPTZ,TIMESTAMPTZ,TIMESTAMPTZ,INT,UUID,INT),
    identity.set_platform_tenant_status(BIGINT,UUID,TEXT,BIGINT,TEXT,TEXT),
    identity.set_platform_identity_status(BIGINT,UUID,TEXT,BIGINT,TEXT,TEXT),
    identity.set_platform_admin_assignment(BIGINT,UUID,BOOLEAN,BIGINT,TEXT,TEXT) TO ld_s01_app;
