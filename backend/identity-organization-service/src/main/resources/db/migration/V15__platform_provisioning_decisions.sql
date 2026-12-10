-- LIV-191. Scope Platform decisions to narrow functions on the S01 runtime connection.
ALTER TABLE identity.platform_authorization_audit
    ALTER COLUMN target_identity_id DROP NOT NULL,
    ADD CONSTRAINT ck_platform_audit_target CHECK (
        target_identity_id IS NOT NULL OR (action = 'PLATFORM_PERMISSION_CATALOG_CHANGED' AND actor_identity_id IS NULL)
    );

CREATE FUNCTION identity.audit_platform_permission_mapping() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE affected BOOLEAN; next_revision BIGINT; change_description TEXT;
BEGIN
    IF TG_OP = 'INSERT' THEN
        SELECT scope_type = 'PLATFORM' INTO affected FROM identity.role_catalog WHERE role_code = NEW.role_code;
        change_description := NEW.role_code || ' / ' || NEW.permission_code;
    ELSIF TG_OP = 'DELETE' THEN
        SELECT scope_type = 'PLATFORM' INTO affected FROM identity.role_catalog WHERE role_code = OLD.role_code;
        change_description := OLD.role_code || ' / ' || OLD.permission_code;
    ELSE
        IF NEW IS NOT DISTINCT FROM OLD THEN RETURN NULL; END IF;
        SELECT EXISTS (SELECT 1 FROM identity.role_catalog WHERE scope_type = 'PLATFORM'
            AND role_code IN (OLD.role_code, NEW.role_code)) INTO affected;
        change_description := OLD.role_code || ' / ' || OLD.permission_code
            || ' -> ' || NEW.role_code || ' / ' || NEW.permission_code;
    END IF;
    IF NOT coalesce(affected, false) THEN RETURN NULL; END IF;

    UPDATE identity.platform_authority_state SET authz_revision = authz_revision + 1
        WHERE singleton RETURNING authz_revision INTO next_revision;
    INSERT INTO identity.platform_authorization_audit (authz_revision, db_actor_name, action, reason)
        VALUES (next_revision, session_user, 'PLATFORM_PERMISSION_CATALOG_CHANGED',
                TG_OP || ' platform role permission: ' || change_description);
    RETURN NULL;
END $$;
REVOKE ALL ON FUNCTION identity.audit_platform_permission_mapping() FROM PUBLIC;
CREATE TRIGGER audit_platform_permission_mapping
    AFTER INSERT OR UPDATE OR DELETE ON identity.role_permissions
    FOR EACH ROW EXECUTE FUNCTION identity.audit_platform_permission_mapping();

INSERT INTO identity.permission_catalog(permission_code) VALUES
    ('PLATFORM_PROVISIONING_REQUEST_READ'), ('PLATFORM_PROVISIONING_REQUEST_DECIDE');
INSERT INTO identity.role_permissions(role_code, permission_code) VALUES
    ('PLATFORM_ADMIN', 'PLATFORM_PROVISIONING_REQUEST_READ'),
    ('PLATFORM_ADMIN', 'PLATFORM_PROVISIONING_REQUEST_DECIDE');

CREATE FUNCTION identity.has_platform_provisioning_permission(required_permission TEXT) RETURNS BOOLEAN
LANGUAGE sql STABLE SET search_path = pg_catalog, identity, pg_temp AS $$
    SELECT EXISTS (SELECT 1 FROM identity.platform_role_assignments a
        JOIN identity.identities i USING (identity_id)
        JOIN identity.role_permissions p USING (role_code)
        WHERE a.identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
          AND i.status = 'ACTIVE' AND a.status = 'ACTIVE' AND p.permission_code = required_permission)
$$;
REVOKE ALL ON FUNCTION identity.has_platform_provisioning_permission(TEXT) FROM PUBLIC;

CREATE FUNCTION identity.read_own_platform_authority()
RETURNS TABLE(roles TEXT[], permissions TEXT[], revision BIGINT)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
    SELECT array_agg(DISTINCT a.role_code::text ORDER BY a.role_code::text),
           coalesce(array_agg(DISTINCT p.permission_code::text ORDER BY p.permission_code::text)
                    FILTER (WHERE p.permission_code IS NOT NULL), ARRAY[]::text[]),
           s.authz_revision
    FROM identity.platform_role_assignments a
    JOIN identity.identities i USING (identity_id)
    LEFT JOIN identity.role_permissions p USING (role_code)
    CROSS JOIN identity.platform_authority_state s
    WHERE a.identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
        AND a.status = 'ACTIVE' AND i.status = 'ACTIVE' AND s.singleton
    GROUP BY s.authz_revision
$$;
REVOKE ALL ON FUNCTION identity.read_own_platform_authority() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION identity.read_own_platform_authority() TO ld_s01_app;

-- Share the Identity row lock with FK key-share locks taken on membership and Platform assignment inserts.
-- Call before replay lookup so concurrent submissions under the same Identity see a committed winner.
CREATE FUNCTION identity.lock_provisioning_request_submitter() RETURNS BOOLEAN
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE actor UUID := NULLIF(current_setting('app.identity_id', true), '')::uuid;
BEGIN
    PERFORM 1 FROM identity.identities WHERE identity_id = actor AND status = 'ACTIVE' FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Inactive Identity' USING ERRCODE = 'P1910'; END IF;
    RETURN EXISTS (SELECT 1 FROM identity.platform_role_assignments
        WHERE identity_id = actor AND status = 'ACTIVE' AND role_code = 'PLATFORM_ADMIN');
END $$;
REVOKE ALL ON FUNCTION identity.lock_provisioning_request_submitter() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION identity.lock_provisioning_request_submitter() TO ld_s01_app;

CREATE POLICY provisioning_request_submit_non_admin ON identity.tenant_provisioning_requests
    AS RESTRICTIVE FOR INSERT TO ld_s01_app
    WITH CHECK (NOT EXISTS (SELECT 1 FROM identity.platform_role_assignments a
        WHERE a.identity_id = requester_identity_id AND a.status = 'ACTIVE' AND a.role_code = 'PLATFORM_ADMIN'));

CREATE INDEX idx_platform_provisioning_queue
    ON identity.tenant_provisioning_requests (status, created_at DESC, request_id DESC);

ALTER TABLE identity.tenant_provisioning_request_audit
    ADD COLUMN decision_key UUID,
    ADD COLUMN decision_fingerprint BYTEA,
    ADD COLUMN decision_version BIGINT,
    ADD COLUMN decision_reason VARCHAR(500),
    ADD COLUMN correlation_id VARCHAR(128),
    ADD CONSTRAINT ck_provisioning_decision_audit CHECK (
        action <> 'REQUEST_DECIDED' OR (
            status IN ('APPROVED', 'REJECTED') AND decision_key IS NOT NULL
            AND decision_fingerprint IS NOT NULL AND octet_length(decision_fingerprint) = 32
            AND decision_version IS NOT NULL AND decision_version > 0
            AND decision_reason IS NOT NULL AND length(decision_reason) BETWEEN 8 AND 500
            AND correlation_id IS NOT NULL
        )
    );
CREATE UNIQUE INDEX uq_provisioning_request_decision
    ON identity.tenant_provisioning_request_audit (request_id) WHERE action = 'REQUEST_DECIDED';

-- TO CURRENT_USER binds these policies to the Flyway migrator. FORCE RLS applies
-- inside the functions too. The application has no table UPDATE or audit privileges.
CREATE POLICY provisioning_request_platform_select ON identity.tenant_provisioning_requests
    FOR SELECT TO CURRENT_USER USING (
        identity.has_platform_provisioning_permission('PLATFORM_PROVISIONING_REQUEST_READ')
        OR identity.has_platform_provisioning_permission('PLATFORM_PROVISIONING_REQUEST_DECIDE')
    );
CREATE POLICY provisioning_request_platform_update ON identity.tenant_provisioning_requests
    FOR UPDATE TO CURRENT_USER
    USING (identity.has_platform_provisioning_permission('PLATFORM_PROVISIONING_REQUEST_DECIDE'))
    WITH CHECK (status IN ('APPROVED', 'REJECTED')
        AND identity.has_platform_provisioning_permission('PLATFORM_PROVISIONING_REQUEST_DECIDE'));
CREATE POLICY provisioning_request_decision_audit_select ON identity.tenant_provisioning_request_audit
    FOR SELECT TO CURRENT_USER USING (action = 'REQUEST_DECIDED'
        AND identity.has_platform_provisioning_permission('PLATFORM_PROVISIONING_REQUEST_DECIDE'));
CREATE POLICY provisioning_request_decision_audit_insert ON identity.tenant_provisioning_request_audit
    FOR INSERT TO CURRENT_USER WITH CHECK (action = 'REQUEST_DECIDED'
        AND actor_identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
        AND identity.has_platform_provisioning_permission('PLATFORM_PROVISIONING_REQUEST_DECIDE'));

CREATE FUNCTION identity.list_platform_provisioning_requests(request_status TEXT, page_offset BIGINT, page_size INT)
RETURNS TABLE(request_id UUID, requester_identity_id UUID, organization_name VARCHAR, purpose VARCHAR,
              status VARCHAR, created_at TIMESTAMPTZ, row_version BIGINT, total_elements BIGINT)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
BEGIN
    IF NOT identity.has_platform_provisioning_permission('PLATFORM_PROVISIONING_REQUEST_READ') THEN
        RAISE EXCEPTION 'Platform queue permission required' USING ERRCODE = 'P1911';
    END IF;
    IF request_status IS NULL OR request_status NOT IN ('PENDING', 'APPROVED', 'REJECTED', 'PROVISIONED')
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
REVOKE ALL ON FUNCTION identity.list_platform_provisioning_requests(TEXT, BIGINT, INT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION identity.list_platform_provisioning_requests(TEXT, BIGINT, INT) TO ld_s01_app;

CREATE FUNCTION identity.decide_platform_provisioning_request(
    target_id UUID, operation_key UUID, decision TEXT, reason TEXT, expected_version BIGINT, correlation TEXT)
RETURNS TABLE(request_id UUID, status VARCHAR, row_version BIGINT, decided_at TIMESTAMPTZ)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
DECLARE actor UUID := NULLIF(current_setting('app.identity_id', true), '')::uuid;
    requester UUID; current_request identity.tenant_provisioning_requests%ROWTYPE;
    prior identity.tenant_provisioning_request_audit%ROWTYPE;
    fingerprint BYTEA; result_status VARCHAR(16); result_version BIGINT; decision_time TIMESTAMPTZ;
BEGIN
    IF NOT identity.has_platform_provisioning_permission('PLATFORM_PROVISIONING_REQUEST_DECIDE') THEN
        RAISE EXCEPTION 'Platform decision permission required' USING ERRCODE = 'P1911';
    END IF;
    IF operation_key IS NULL OR target_id IS NULL OR decision IS NULL OR decision NOT IN ('APPROVE', 'REJECT')
        OR reason IS NULL OR length(reason) NOT BETWEEN 8 AND 500 OR expected_version IS NULL OR expected_version < 0
        OR correlation IS NULL OR correlation !~ '^[A-Za-z0-9._:-]{1,128}$' THEN
        RAISE EXCEPTION 'Invalid decision parameters' USING ERRCODE = '22023';
    END IF;

    SELECT r.requester_identity_id INTO requester FROM identity.tenant_provisioning_requests r
        WHERE r.request_id = target_id;
    -- Lock Identities in UUID order, then the current grant, then the target request.
    -- A grant revoke updates the same assignment row. The permission lock also fences catalog revocation.
    PERFORM 1 FROM identity.identities i
        WHERE i.identity_id IN (actor, requester) ORDER BY i.identity_id FOR UPDATE;
    PERFORM 1 FROM identity.platform_role_assignments a
        JOIN identity.identities i USING (identity_id)
        JOIN identity.role_permissions p USING (role_code)
        WHERE a.identity_id = actor AND i.status = 'ACTIVE' AND a.status = 'ACTIVE'
            AND p.permission_code = 'PLATFORM_PROVISIONING_REQUEST_DECIDE'
        FOR SHARE OF a, p;
    IF NOT FOUND THEN RAISE EXCEPTION 'Platform decision permission required' USING ERRCODE = 'P1911'; END IF;

    SELECT r.* INTO current_request FROM identity.tenant_provisioning_requests r
        WHERE r.request_id = target_id FOR UPDATE;
    IF NOT FOUND THEN RAISE EXCEPTION 'Provisioning request not found' USING ERRCODE = 'P1912'; END IF;

    fingerprint := sha256(convert_to(jsonb_build_array(decision, reason, expected_version)::text, 'UTF8'));
    SELECT a.* INTO prior FROM identity.tenant_provisioning_request_audit a
        WHERE a.request_id = target_id AND a.action = 'REQUEST_DECIDED';
    IF FOUND AND prior.actor_identity_id = actor AND prior.decision_key = operation_key THEN
        IF prior.decision_fingerprint IS DISTINCT FROM fingerprint THEN
            RAISE EXCEPTION 'Decision key already used' USING ERRCODE = 'P1913';
        END IF;
        RETURN QUERY SELECT prior.request_id, prior.status, prior.decision_version, prior.occurred_at;
        RETURN;
    END IF;

    IF current_request.status <> 'PENDING' THEN
        RAISE EXCEPTION 'Provisioning request already decided' USING ERRCODE = 'P1914';
    END IF;
    IF current_request.row_version <> expected_version THEN
        RAISE EXCEPTION 'Provisioning request version changed' USING ERRCODE = 'P1915';
    END IF;
    IF decision = 'APPROVE' AND (
        NOT EXISTS (SELECT 1 FROM identity.identities i WHERE i.identity_id = requester AND i.status = 'ACTIVE')
        OR EXISTS (SELECT 1 FROM identity.tenant_memberships m WHERE m.identity_id = requester AND m.status = 'ACTIVE')
        OR EXISTS (SELECT 1 FROM identity.platform_role_assignments a
                   WHERE a.identity_id = requester AND a.status = 'ACTIVE' AND a.role_code = 'PLATFORM_ADMIN')
    ) THEN
        RAISE EXCEPTION 'Requester is ineligible for provisioning' USING ERRCODE = 'P1916';
    END IF;

    result_status := CASE decision WHEN 'APPROVE' THEN 'APPROVED' ELSE 'REJECTED' END;
    decision_time := clock_timestamp();
    UPDATE identity.tenant_provisioning_requests r
        SET status = result_status, row_version = r.row_version + 1
        WHERE r.request_id = target_id
        RETURNING r.row_version INTO STRICT result_version;
    INSERT INTO identity.tenant_provisioning_request_audit
        (request_id, actor_identity_id, action, status, occurred_at, decision_key, decision_fingerprint,
         decision_version, decision_reason, correlation_id)
        VALUES (target_id, actor, 'REQUEST_DECIDED', result_status, decision_time, operation_key, fingerprint,
                result_version, reason, correlation);
    RETURN QUERY SELECT target_id, result_status, result_version, decision_time;
END $$;
REVOKE ALL ON FUNCTION identity.decide_platform_provisioning_request(UUID, UUID, TEXT, TEXT, BIGINT, TEXT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION identity.decide_platform_provisioning_request(UUID, UUID, TEXT, TEXT, BIGINT, TEXT) TO ld_s01_app;
