-- LIV-192. Cluster role setup runs before Flyway as a DBA, like the tenant writer.
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_roles w
        JOIN pg_auth_members m ON m.roleid = w.oid
        JOIN pg_roles a ON a.oid = m.member
        WHERE w.rolname = 'ld_s01_platform_provision_writer' AND a.rolname = 'ld_s01_app'
          AND NOT (w.rolcanlogin OR w.rolsuper OR w.rolbypassrls OR w.rolcreaterole OR w.rolcreatedb OR w.rolreplication)
          AND NOT m.inherit_option AND m.set_option AND NOT m.admin_option
    ) THEN
        RAISE EXCEPTION 'Run platform-provisioning-writer-role.sql before V16';
    END IF;
END $$;

ALTER TABLE identity.tenant_provisioning_requests DROP CONSTRAINT tenant_provisioning_requests_status_check;
ALTER TABLE identity.tenant_provisioning_requests ADD CONSTRAINT tenant_provisioning_requests_status_check
    CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'PROVISIONED', 'INVALIDATED'));

CREATE OR REPLACE FUNCTION identity.guard_tenant_provisioning_request_status() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, identity, pg_temp AS $$
BEGIN
    IF OLD.status IS DISTINCT FROM NEW.status AND NOT (
        (OLD.status = 'PENDING' AND NEW.status IN ('APPROVED', 'REJECTED'))
        OR (OLD.status = 'APPROVED' AND NEW.status IN ('PROVISIONED', 'INVALIDATED'))
    ) THEN
        RAISE EXCEPTION 'Invalid tenant provisioning request status transition' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;

CREATE TABLE identity.tenant_provisioning_receipts (
    request_id UUID PRIMARY KEY REFERENCES identity.tenant_provisioning_requests(request_id),
    actor_identity_id UUID NOT NULL REFERENCES identity.identities(identity_id),
    operation_key UUID NOT NULL,
    fingerprint BYTEA NOT NULL CHECK (octet_length(fingerprint) = 32),
    transaction_id xid8 NOT NULL,
    expected_version BIGINT NOT NULL CHECK (expected_version >= 0),
    outcome VARCHAR(16) NOT NULL CHECK (outcome IN ('PREPARED', 'PROVISIONED', 'INVALIDATED')),
    tenant_id UUID UNIQUE REFERENCES identity.tenants(tenant_id) DEFERRABLE INITIALLY DEFERRED,
    tenant_name VARCHAR(255) NOT NULL,
    initial_owner_identity_id UUID NOT NULL REFERENCES identity.identities(identity_id),
    initial_owner_membership_id UUID,
    completed_at TIMESTAMPTZ,
    correlation_id VARCHAR(128) NOT NULL,
    UNIQUE (actor_identity_id, operation_key),
    FOREIGN KEY (tenant_id, initial_owner_membership_id, initial_owner_identity_id)
        REFERENCES identity.tenant_memberships (tenant_id, membership_id, identity_id),
    CHECK (
        (outcome = 'PREPARED' AND tenant_id IS NOT NULL AND initial_owner_membership_id IS NULL AND completed_at IS NULL)
        OR (outcome = 'PROVISIONED' AND tenant_id IS NOT NULL AND initial_owner_membership_id IS NOT NULL
            AND completed_at IS NOT NULL)
        OR (outcome = 'INVALIDATED' AND tenant_id IS NULL AND initial_owner_membership_id IS NULL
            AND completed_at IS NOT NULL)
    )
);
ALTER TABLE identity.tenant_provisioning_receipts ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.tenant_provisioning_receipts FORCE ROW LEVEL SECURITY;
CREATE POLICY provisioning_receipt_actor ON identity.tenant_provisioning_receipts
    FOR ALL TO CURRENT_USER
    USING (session_user = 'ld_s01_app'
        AND actor_identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid)
    WITH CHECK (session_user = 'ld_s01_app'
        AND actor_identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid);

-- The migration owner uses these policies only through the narrow command functions.
CREATE POLICY provisioning_execution_select ON identity.tenant_provisioning_requests
    FOR SELECT TO CURRENT_USER USING (
        session_user = 'ld_s01_app'
        AND identity.has_platform_provisioning_permission('PLATFORM_TENANT_PROVISION')
        AND identity.has_platform_provisioning_permission('PLATFORM_INITIAL_OWNER_ASSIGN'));
CREATE POLICY provisioning_execution_update ON identity.tenant_provisioning_requests
    FOR UPDATE TO CURRENT_USER USING (
        session_user = 'ld_s01_app'
        AND identity.has_platform_provisioning_permission('PLATFORM_TENANT_PROVISION')
        AND identity.has_platform_provisioning_permission('PLATFORM_INITIAL_OWNER_ASSIGN'))
    WITH CHECK (status IN ('PROVISIONED', 'INVALIDATED')
        AND session_user = 'ld_s01_app'
        AND identity.has_platform_provisioning_permission('PLATFORM_TENANT_PROVISION')
        AND identity.has_platform_provisioning_permission('PLATFORM_INITIAL_OWNER_ASSIGN'));

CREATE POLICY provisioning_execution_audit_read ON identity.tenant_provisioning_request_audit
    FOR SELECT TO CURRENT_USER USING (action IN ('REQUEST_DECIDED', 'TENANT_PROVISIONED', 'APPROVAL_INVALIDATED')
        AND session_user = 'ld_s01_app'
        AND identity.has_platform_provisioning_permission('PLATFORM_TENANT_PROVISION')
        AND identity.has_platform_provisioning_permission('PLATFORM_INITIAL_OWNER_ASSIGN'));
CREATE POLICY provisioning_execution_audit_insert ON identity.tenant_provisioning_request_audit
    FOR INSERT TO CURRENT_USER WITH CHECK (
        ((action = 'TENANT_PROVISIONED' AND status = 'PROVISIONED')
          OR (action = 'APPROVAL_INVALIDATED' AND status = 'INVALIDATED'))
        AND correlation_id IS NOT NULL
        AND actor_identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
        AND session_user = 'ld_s01_app'
        AND identity.has_platform_provisioning_permission('PLATFORM_TENANT_PROVISION')
        AND identity.has_platform_provisioning_permission('PLATFORM_INITIAL_OWNER_ASSIGN'));
CREATE UNIQUE INDEX uq_request_execution_audit ON identity.tenant_provisioning_request_audit (request_id)
    WHERE action IN ('TENANT_PROVISIONED', 'APPROVAL_INVALIDATED');

-- A valid claim is tied to a database transaction, not just to values stored in app.* GUCs.
CREATE FUNCTION identity.matches_platform_provisioning_claim(
    for_tenant UUID, for_owner UUID DEFAULT NULL, for_name TEXT DEFAULT NULL)
RETURNS BOOLEAN
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
    SELECT session_user = 'ld_s01_app'
        AND current_setting('role', true) = 'ld_s01_platform_provision_writer'
        AND for_tenant = NULLIF(current_setting('app.tenant_id', true), '')::uuid
        AND EXISTS (SELECT 1 FROM identity.tenant_provisioning_receipts r
            WHERE r.transaction_id = pg_current_xact_id_if_assigned()
              AND r.tenant_id = for_tenant AND r.outcome = 'PREPARED'
              AND (for_owner IS NULL OR r.initial_owner_identity_id = for_owner)
              AND (for_name IS NULL OR r.tenant_name = for_name))
$$;
REVOKE ALL ON FUNCTION identity.matches_platform_provisioning_claim(UUID, UUID, TEXT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION identity.matches_platform_provisioning_claim(UUID, UUID, TEXT)
    TO ld_s01_platform_provision_writer;

CREATE FUNCTION identity.prepared_platform_owner_is_active(for_owner UUID) RETURNS BOOLEAN
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
    SELECT identity.matches_platform_provisioning_claim(
            NULLIF(current_setting('app.tenant_id', true), '')::uuid, for_owner)
        AND EXISTS (SELECT 1 FROM identity.identities WHERE identity_id = for_owner AND status = 'ACTIVE')
$$;
REVOKE ALL ON FUNCTION identity.prepared_platform_owner_is_active(UUID) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION identity.prepared_platform_owner_is_active(UUID) TO ld_s01_platform_provision_writer;

GRANT USAGE ON SCHEMA identity TO ld_s01_platform_provision_writer;
-- Hibernate merges Tenant because its UUID is assigned and it has no @Version.
GRANT SELECT (tenant_id, name, status, authz_revision),
    INSERT (tenant_id, name, status, authz_revision) ON identity.tenants TO ld_s01_platform_provision_writer;
GRANT SELECT (tenant_id, membership_id, identity_id, status),
    INSERT (membership_id, tenant_id, identity_id, status, joined_at, ended_at, row_version)
    ON identity.tenant_memberships TO ld_s01_platform_provision_writer;
GRANT INSERT (assignment_id, tenant_id, tenant_membership_id, role_code, status, ended_at, row_version)
    ON identity.tenant_role_assignments TO ld_s01_platform_provision_writer;

-- V3 PUBLIC permissive policies still apply. The restrictive policies require the recorded claim as well.
CREATE POLICY platform_writer_tenant_read ON identity.tenants AS RESTRICTIVE
    FOR SELECT TO ld_s01_platform_provision_writer USING (identity.matches_platform_provisioning_claim(tenant_id));
CREATE POLICY platform_writer_tenant_insert ON identity.tenants AS RESTRICTIVE
    FOR INSERT TO ld_s01_platform_provision_writer WITH CHECK (
        status = 'ACTIVE' AND authz_revision = 1 AND identity.matches_platform_provisioning_claim(tenant_id, NULL, name));
CREATE POLICY platform_writer_membership_read ON identity.tenant_memberships AS RESTRICTIVE
    FOR SELECT TO ld_s01_platform_provision_writer USING (identity.matches_platform_provisioning_claim(tenant_id, identity_id));
CREATE POLICY platform_writer_membership_insert ON identity.tenant_memberships AS RESTRICTIVE
    FOR INSERT TO ld_s01_platform_provision_writer WITH CHECK (
        status = 'ACTIVE' AND ended_at IS NULL AND row_version = 0
        AND identity.matches_platform_provisioning_claim(tenant_id, identity_id));
CREATE POLICY platform_writer_owner_insert ON identity.tenant_role_assignments AS RESTRICTIVE
    FOR INSERT TO ld_s01_platform_provision_writer WITH CHECK (
        role_code = 'TENANT_OWNER' AND status = 'ACTIVE' AND ended_at IS NULL AND row_version = 0
        AND EXISTS (SELECT 1 FROM identity.tenant_memberships m
            WHERE m.tenant_id = tenant_role_assignments.tenant_id
              AND m.membership_id = tenant_role_assignments.tenant_membership_id AND m.status = 'ACTIVE'
              AND identity.matches_platform_provisioning_claim(m.tenant_id, m.identity_id)));

-- Preserve the V15 decision functions. Only the queue gains the terminal invalidation filter.
CREATE OR REPLACE FUNCTION identity.list_platform_provisioning_requests(request_status TEXT, page_offset BIGINT, page_size INT)
RETURNS TABLE(request_id UUID, requester_identity_id UUID, organization_name VARCHAR, purpose VARCHAR,
              status VARCHAR, created_at TIMESTAMPTZ, row_version BIGINT, total_elements BIGINT)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
BEGIN
    IF NOT identity.has_platform_provisioning_permission('PLATFORM_PROVISIONING_REQUEST_READ') THEN
        RAISE EXCEPTION 'Platform queue permission required' USING ERRCODE = 'P1911';
    END IF;
    IF request_status IS NULL OR request_status NOT IN ('PENDING', 'APPROVED', 'REJECTED', 'PROVISIONED', 'INVALIDATED')
        OR page_offset IS NULL OR page_offset < 0 OR page_size IS NULL OR page_size NOT BETWEEN 1 AND 100 THEN
        RAISE EXCEPTION 'Invalid queue parameters' USING ERRCODE = '22023';
    END IF;
    RETURN QUERY
        SELECT q.request_id, q.requester_identity_id, q.organization_name, q.purpose,
               q.status, q.created_at, q.row_version, c.total
        FROM (SELECT count(*) AS total FROM identity.tenant_provisioning_requests r
              WHERE r.status = request_status) c
        LEFT JOIN LATERAL (
            SELECT r.request_id, r.requester_identity_id, r.organization_name, r.purpose,
                   r.status, r.created_at, r.row_version
            FROM identity.tenant_provisioning_requests r WHERE r.status = request_status
            ORDER BY r.created_at DESC, r.request_id DESC LIMIT page_size OFFSET page_offset
        ) q ON true
        ORDER BY q.created_at DESC, q.request_id DESC;
END $$;

CREATE FUNCTION identity.prepare_http_tenant_provisioning(
    target UUID, operation UUID, expected BIGINT, correlation TEXT)
RETURNS TABLE(outcome VARCHAR, first_application BOOLEAN, request_id UUID, tenant_id UUID, tenant_name VARCHAR,
              owner_identity_id UUID, owner_membership_id UUID, provisioned_at TIMESTAMPTZ)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE
    actor UUID := NULLIF(current_setting('app.identity_id', true), '')::uuid;
    requester UUID;
    locked_permissions TEXT[];
    pending identity.tenant_provisioning_requests%ROWTYPE;
    prior identity.tenant_provisioning_receipts%ROWTYPE;
    operation_fingerprint BYTEA;
    new_tenant UUID;
BEGIN
    IF session_user <> 'ld_s01_app'
        OR NOT identity.has_platform_provisioning_permission('PLATFORM_TENANT_PROVISION')
        OR NOT identity.has_platform_provisioning_permission('PLATFORM_INITIAL_OWNER_ASSIGN') THEN
        RAISE EXCEPTION 'Platform provisioning permission required' USING ERRCODE = 'P1921';
    END IF;
    IF target IS NULL OR operation IS NULL OR expected IS NULL OR expected < 0
        OR correlation IS NULL OR correlation !~ '^[A-Za-z0-9._:-]{1,128}$' THEN
        RAISE EXCEPTION 'Invalid provisioning parameters' USING ERRCODE = '22023';
    END IF;

    SELECT r.requester_identity_id INTO requester FROM identity.tenant_provisioning_requests r
        WHERE r.request_id = target;
    -- Match V15. These Identity row locks also serialize same-actor reuse of a key across requests.
    PERFORM 1 FROM identity.identities i
        WHERE i.identity_id IN (actor, requester) ORDER BY i.identity_id FOR UPDATE;

    SELECT array_agg(DISTINCT locked.permission_code) INTO locked_permissions FROM (
        SELECT p.permission_code FROM identity.platform_role_assignments a
        JOIN identity.identities i USING (identity_id)
        JOIN identity.role_permissions p USING (role_code)
        WHERE a.identity_id = actor AND i.status = 'ACTIVE' AND a.status = 'ACTIVE'
          AND p.permission_code IN ('PLATFORM_TENANT_PROVISION', 'PLATFORM_INITIAL_OWNER_ASSIGN')
        ORDER BY a.assignment_id, p.permission_code FOR SHARE OF a, p
    ) locked;
    IF cardinality(locked_permissions) IS DISTINCT FROM 2 THEN
        RAISE EXCEPTION 'Platform provisioning permission required' USING ERRCODE = 'P1921';
    END IF;

    operation_fingerprint := sha256(convert_to(jsonb_build_array(target, expected)::text, 'UTF8'));
    SELECT e.* INTO prior FROM identity.tenant_provisioning_receipts e
        WHERE e.actor_identity_id = actor AND e.operation_key = operation;
    IF FOUND THEN
        IF prior.fingerprint IS DISTINCT FROM operation_fingerprint THEN
            RAISE EXCEPTION 'Provisioning key already used' USING ERRCODE = 'P1923';
        END IF;
        IF prior.outcome = 'PREPARED' THEN
            RAISE EXCEPTION 'Provisioning receipt cannot be replayed before completion' USING ERRCODE = '23514';
        END IF;
        RETURN QUERY SELECT prior.outcome, false, prior.request_id, prior.tenant_id, prior.tenant_name,
                            prior.initial_owner_identity_id, prior.initial_owner_membership_id, prior.completed_at;
        RETURN;
    END IF;

    SELECT r.* INTO pending FROM identity.tenant_provisioning_requests r
        WHERE r.request_id = target FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Provisioning request not found' USING ERRCODE = 'P1922'; END IF;
    IF pending.status = 'PROVISIONED' THEN
        RAISE EXCEPTION 'Request already provisioned' USING ERRCODE = 'P1926';
    END IF;
    IF pending.status = 'INVALIDATED' THEN
        RAISE EXCEPTION 'Approval already invalidated' USING ERRCODE = 'P1928';
    END IF;
    IF pending.status <> 'APPROVED' THEN
        RAISE EXCEPTION 'Request is not approved' USING ERRCODE = 'P1924';
    END IF;
    IF pending.row_version <> expected THEN
        RAISE EXCEPTION 'Provisioning request version changed' USING ERRCODE = 'P1925';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM identity.tenant_provisioning_request_audit a
            WHERE a.request_id = target AND a.action = 'REQUEST_DECIDED'
              AND a.status = 'APPROVED' AND a.decision_version = pending.row_version) THEN
        RAISE EXCEPTION 'Approval cannot be verified' USING ERRCODE = 'P1927';
    END IF;

    IF NOT EXISTS (SELECT 1 FROM identity.identities i WHERE i.identity_id = requester AND i.status = 'ACTIVE')
        OR EXISTS (SELECT 1 FROM identity.tenant_memberships m WHERE m.identity_id = requester AND m.status = 'ACTIVE')
        OR EXISTS (SELECT 1 FROM identity.platform_role_assignments a
                   WHERE a.identity_id = requester AND a.role_code = 'PLATFORM_ADMIN' AND a.status = 'ACTIVE') THEN
        INSERT INTO identity.tenant_provisioning_receipts
            (request_id, actor_identity_id, operation_key, fingerprint, transaction_id, expected_version, outcome,
             tenant_name, initial_owner_identity_id, completed_at, correlation_id)
        VALUES (target, actor, operation, operation_fingerprint, pg_current_xact_id(), expected, 'INVALIDATED',
                pending.organization_name, requester, clock_timestamp(), correlation)
        RETURNING * INTO prior;
        UPDATE identity.tenant_provisioning_requests r SET status = 'INVALIDATED', row_version = expected + 1
            WHERE r.request_id = target;
        INSERT INTO identity.tenant_provisioning_request_audit
            (request_id, actor_identity_id, action, status, occurred_at, correlation_id)
        VALUES (target, actor, 'APPROVAL_INVALIDATED', 'INVALIDATED', prior.completed_at, correlation);
        RETURN QUERY SELECT prior.outcome, true, prior.request_id, prior.tenant_id, prior.tenant_name,
                            prior.initial_owner_identity_id, prior.initial_owner_membership_id, prior.completed_at;
        RETURN;
    END IF;

    new_tenant := gen_random_uuid();
    IF EXISTS (SELECT 1 FROM identity.tenants t WHERE t.tenant_id = new_tenant) THEN
        RAISE EXCEPTION 'Generated tenant ID is already allocated' USING ERRCODE = '23505';
    END IF;
    INSERT INTO identity.tenant_provisioning_receipts
        (request_id, actor_identity_id, operation_key, fingerprint, transaction_id, expected_version, outcome,
         tenant_id, tenant_name, initial_owner_identity_id, correlation_id)
    VALUES (target, actor, operation, operation_fingerprint, pg_current_xact_id(), expected, 'PREPARED',
            new_tenant, pending.organization_name, requester, correlation)
    RETURNING * INTO prior;

    PERFORM set_config('app.tenant_id', new_tenant::text, true),
            set_config('app.actor_identity_id', actor::text, true),
            set_config('app.actor_kind', 'USER', true),
            set_config('app.actor_ref', actor::text, true),
            set_config('app.change_reason', 'Provision approved request ' || target::text, true);
    RETURN QUERY SELECT prior.outcome, true, prior.request_id, prior.tenant_id, prior.tenant_name,
                        prior.initial_owner_identity_id, prior.initial_owner_membership_id, prior.completed_at;
END $$;
REVOKE ALL ON FUNCTION identity.prepare_http_tenant_provisioning(UUID, UUID, BIGINT, TEXT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION identity.prepare_http_tenant_provisioning(UUID, UUID, BIGINT, TEXT) TO ld_s01_app;

CREATE FUNCTION identity.finish_http_tenant_provisioning(target UUID, owner_membership UUID)
RETURNS TABLE(outcome VARCHAR, first_application BOOLEAN, request_id UUID, tenant_id UUID, tenant_name VARCHAR,
              owner_identity_id UUID, owner_membership_id UUID, provisioned_at TIMESTAMPTZ)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE receipt identity.tenant_provisioning_receipts%ROWTYPE;
BEGIN
    SELECT e.* INTO STRICT receipt FROM identity.tenant_provisioning_receipts e
        WHERE e.request_id = target AND e.transaction_id = pg_current_xact_id_if_assigned()
          AND e.outcome = 'PREPARED' FOR UPDATE;

    IF NOT EXISTS (
        SELECT 1 FROM identity.tenants t
        JOIN identity.tenant_memberships m USING (tenant_id)
        JOIN identity.tenant_role_assignments a ON a.tenant_id = m.tenant_id AND a.tenant_membership_id = m.membership_id
        WHERE t.tenant_id = receipt.tenant_id AND t.name = receipt.tenant_name AND t.status = 'ACTIVE'
          AND m.membership_id = owner_membership AND m.identity_id = receipt.initial_owner_identity_id AND m.status = 'ACTIVE'
          AND a.status = 'ACTIVE' AND a.role_code = 'TENANT_OWNER'
    ) THEN
        RAISE EXCEPTION 'Initial Tenant Owner was not established' USING ERRCODE = '23514';
    END IF;

    UPDATE identity.tenant_provisioning_requests r SET status='PROVISIONED', row_version = receipt.expected_version + 1
        WHERE r.request_id = target AND r.status='APPROVED' AND r.row_version=receipt.expected_version;
    IF NOT FOUND THEN RAISE EXCEPTION 'Prepared request changed' USING ERRCODE = '23514'; END IF;

    UPDATE identity.tenant_provisioning_receipts e SET outcome='PROVISIONED',
        initial_owner_membership_id=owner_membership, completed_at=clock_timestamp()
        WHERE e.request_id=target RETURNING e.* INTO receipt;
    INSERT INTO identity.tenant_provisioning_request_audit
        (request_id, actor_identity_id, action, status, occurred_at, correlation_id)
    VALUES (target, receipt.actor_identity_id, 'TENANT_PROVISIONED', 'PROVISIONED',
            receipt.completed_at, receipt.correlation_id);
    RETURN QUERY SELECT receipt.outcome, true, receipt.request_id, receipt.tenant_id, receipt.tenant_name,
                        receipt.initial_owner_identity_id, receipt.initial_owner_membership_id, receipt.completed_at;
END $$;
REVOKE ALL ON FUNCTION identity.finish_http_tenant_provisioning(UUID, UUID) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION identity.finish_http_tenant_provisioning(UUID, UUID) TO ld_s01_app;

CREATE FUNCTION identity.assert_http_tenant_provisioning_complete() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE receipt identity.tenant_provisioning_receipts%ROWTYPE;
BEGIN
    SELECT e.* INTO receipt FROM identity.tenant_provisioning_receipts e WHERE e.request_id = NEW.request_id;
    IF NOT FOUND OR receipt.outcome = 'PREPARED' OR NOT EXISTS (
        SELECT 1 FROM identity.tenant_provisioning_requests r JOIN identity.tenant_provisioning_request_audit a
          ON r.request_id = a.request_id
        WHERE r.request_id = receipt.request_id AND r.status = receipt.outcome
          AND r.row_version = receipt.expected_version + 1 AND a.status = receipt.outcome
          AND a.actor_identity_id = receipt.actor_identity_id AND a.correlation_id = receipt.correlation_id
          AND a.action = CASE receipt.outcome WHEN 'PROVISIONED' THEN 'TENANT_PROVISIONED' ELSE 'APPROVAL_INVALIDATED' END
    ) THEN
        RAISE EXCEPTION 'Incomplete HTTP tenant provisioning' USING ERRCODE = '23514';
    END IF;
    IF receipt.outcome = 'PROVISIONED' AND NOT EXISTS (
        SELECT 1 FROM identity.tenants t
        JOIN identity.tenant_memberships m USING (tenant_id)
        JOIN identity.tenant_role_assignments a ON a.tenant_id=m.tenant_id AND a.tenant_membership_id=m.membership_id
        WHERE t.tenant_id=receipt.tenant_id AND t.status='ACTIVE'
          AND m.membership_id=receipt.initial_owner_membership_id AND m.identity_id=receipt.initial_owner_identity_id
          AND m.status='ACTIVE' AND a.status='ACTIVE' AND a.role_code='TENANT_OWNER'
    ) THEN
        RAISE EXCEPTION 'Provisioned Tenant requires an active Initial Owner' USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END $$;
REVOKE ALL ON FUNCTION identity.assert_http_tenant_provisioning_complete() FROM PUBLIC;
CREATE CONSTRAINT TRIGGER require_complete_http_tenant_provisioning
    AFTER INSERT OR UPDATE ON identity.tenant_provisioning_receipts
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
    EXECUTE FUNCTION identity.assert_http_tenant_provisioning_complete();

-- Keep the existing tenant revision chain and record the verified HTTP actor.
CREATE OR REPLACE FUNCTION identity.record_tenant_creation() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE next_revision BIGINT; actor UUID; kind TEXT := 'DBA'; ref TEXT := session_user;
BEGIN
    actor := NULLIF(current_setting('app.actor_identity_id', true), '')::uuid;
    IF session_user = 'ld_s01_app' THEN
        IF NOT coalesce(identity.matches_platform_provisioning_claim(NEW.tenant_id, NULL, NEW.name), false)
            OR actor IS DISTINCT FROM NULLIF(current_setting('app.identity_id', true), '')::uuid
            OR actor IS NULL THEN
            RAISE EXCEPTION 'Prepared HTTP Tenant creation required';
        END IF;
        kind := 'USER'; ref := actor::text;
    ELSIF NOT (SELECT rolsuper FROM pg_roles WHERE rolname = session_user)
       AND EXISTS (SELECT 1 FROM pg_roles r WHERE r.rolname = 'ld_s01_provisioner'
                   AND pg_has_role(session_user, r.oid, 'member')) THEN
        IF actor IS NULL OR NOT EXISTS
            (SELECT 1 FROM identity.operator_principals p WHERE p.db_login_name = session_user
             AND p.identity_id = actor AND p.status = 'ACTIVE') THEN
            RAISE EXCEPTION 'Authenticated operator actor required';
        END IF;
        kind := 'OPERATOR';
    END IF;
    UPDATE identity.tenants SET authz_revision = authz_revision + 1
        WHERE tenant_id = NEW.tenant_id RETURNING authz_revision INTO next_revision;
    INSERT INTO identity.authorization_audit
        (tenant_id, authz_revision, actor_identity_id, db_actor_name, action, target_table, target_id, reason, actor_kind, actor_ref)
    VALUES (NEW.tenant_id, next_revision,
        actor, session_user,
        'CREATE', 'tenants', NEW.tenant_id,
        NULLIF(current_setting('app.change_reason', true), ''), kind, ref);
    RETURN NEW;
END $$;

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
    ELSIF session_user = 'ld_s01_app' AND TG_TABLE_NAME = 'tenant_role_assignments'
        AND current_setting('role', true) = 'ld_s01_platform_provision_writer' THEN
        IF TG_OP <> 'INSERT' OR NOT coalesce(identity.matches_platform_provisioning_claim(affected_tenant), false)
            OR actor IS DISTINCT FROM NULLIF(current_setting('app.identity_id', true), '')::uuid
            OR actor IS NULL THEN
            RAISE EXCEPTION 'Prepared HTTP Initial Owner assignment required';
        END IF;
        kind := 'USER'; ref := actor::text;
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
