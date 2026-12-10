-- LIV-190: pre-tenant requests are scoped to the authenticated Identity.
CREATE TABLE identity.tenant_provisioning_requests (
    request_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    requester_identity_id UUID NOT NULL REFERENCES identity.identities(identity_id),
    idempotency_key UUID NOT NULL,
    request_sha256 VARCHAR(64) NOT NULL CHECK (request_sha256 ~ '^[0-9a-f]{64}$'),
    organization_name VARCHAR(255) NOT NULL CHECK (btrim(organization_name) <> ''),
    purpose VARCHAR(500),
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'PROVISIONED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    row_version BIGINT NOT NULL DEFAULT 0,
    UNIQUE (requester_identity_id, idempotency_key)
);
CREATE UNIQUE INDEX uq_open_tenant_provisioning_request
    ON identity.tenant_provisioning_requests(requester_identity_id)
    WHERE status IN ('PENDING', 'APPROVED');
CREATE INDEX idx_tenant_provisioning_request_own_page
    ON identity.tenant_provisioning_requests(requester_identity_id, created_at DESC, request_id DESC);

ALTER TABLE identity.tenant_provisioning_requests ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.tenant_provisioning_requests FORCE ROW LEVEL SECURITY;
CREATE POLICY provisioning_request_own_read ON identity.tenant_provisioning_requests
    FOR SELECT TO ld_s01_app
    USING (requester_identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid);
CREATE POLICY provisioning_request_own_submit ON identity.tenant_provisioning_requests
    FOR INSERT TO ld_s01_app
    WITH CHECK (
        requester_identity_id = NULLIF(current_setting('app.identity_id', true), '')::uuid
        AND status = 'PENDING'
        AND EXISTS (SELECT 1 FROM identity.identities i
                    WHERE i.identity_id = requester_identity_id AND i.status = 'ACTIVE')
    );
GRANT SELECT ON identity.tenant_provisioning_requests TO ld_s01_app;
GRANT INSERT (requester_identity_id, idempotency_key, request_sha256, organization_name, purpose)
    ON identity.tenant_provisioning_requests TO ld_s01_app;

CREATE FUNCTION identity.guard_tenant_provisioning_request_status() RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog, identity, pg_temp AS $$
BEGIN
    IF OLD.status IS DISTINCT FROM NEW.status AND NOT (
        (OLD.status = 'PENDING' AND NEW.status IN ('APPROVED', 'REJECTED'))
        OR (OLD.status = 'APPROVED' AND NEW.status = 'PROVISIONED')
    ) THEN
        RAISE EXCEPTION 'Invalid tenant provisioning request status transition' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION identity.guard_tenant_provisioning_request_status() FROM PUBLIC;
CREATE TRIGGER guard_tenant_provisioning_request_status
    BEFORE UPDATE OF status ON identity.tenant_provisioning_requests
    FOR EACH ROW EXECUTE FUNCTION identity.guard_tenant_provisioning_request_status();

CREATE TABLE identity.tenant_provisioning_request_audit (
    audit_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    request_id UUID NOT NULL REFERENCES identity.tenant_provisioning_requests(request_id),
    actor_identity_id UUID NOT NULL REFERENCES identity.identities(identity_id),
    action VARCHAR(40) NOT NULL,
    status VARCHAR(16) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
ALTER TABLE identity.tenant_provisioning_request_audit ENABLE ROW LEVEL SECURITY;
ALTER TABLE identity.tenant_provisioning_request_audit FORCE ROW LEVEL SECURITY;
CREATE POLICY provisioning_request_audit_trigger_insert ON identity.tenant_provisioning_request_audit
    FOR INSERT TO CURRENT_USER WITH CHECK (action = 'REQUEST_CREATED' AND status = 'PENDING');

CREATE FUNCTION identity.audit_tenant_provisioning_request_creation() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, identity, pg_temp AS $$
BEGIN
    INSERT INTO identity.tenant_provisioning_request_audit(request_id, actor_identity_id, action, status)
    VALUES (NEW.request_id, NEW.requester_identity_id, 'REQUEST_CREATED', NEW.status);
    RETURN NEW;
END $$;
REVOKE ALL ON FUNCTION identity.audit_tenant_provisioning_request_creation() FROM PUBLIC;
CREATE TRIGGER audit_tenant_provisioning_request_creation
    AFTER INSERT ON identity.tenant_provisioning_requests
    FOR EACH ROW EXECUTE FUNCTION identity.audit_tenant_provisioning_request_creation();
