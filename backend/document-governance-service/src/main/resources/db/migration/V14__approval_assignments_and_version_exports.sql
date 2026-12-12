-- API-126 Manager approval assignment and API-128/129 controlled Git export history.
-- Exports are only queued here; S02 executes them later (API-072/073) and does not write this table.

CREATE TABLE IF NOT EXISTS document.approval_assignments (
    assignment_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    document_version_id UUID NOT NULL REFERENCES document.document_versions (document_version_id) ON DELETE RESTRICT,
    assignee_identity_id UUID NOT NULL,
    assigned_by_identity_id UUID NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('ACTIVE', 'SUPERSEDED')),
    reason VARCHAR(1000),
    correlation_id VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT ck_approval_assignment_not_self CHECK (assignee_identity_id <> assigned_by_identity_id)
);

-- At most one ACTIVE assignment per version; reassignment supersedes the previous row in the same transaction.
CREATE UNIQUE INDEX IF NOT EXISTS uq_active_approval_assignment
    ON document.approval_assignments (tenant_id, document_version_id)
    WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS document.version_exports (
    export_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    document_version_id UUID NOT NULL REFERENCES document.document_versions (document_version_id) ON DELETE RESTRICT,
    workspace_id UUID NOT NULL,
    repository_connection_id UUID NOT NULL,
    requested_by_identity_id UUID NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_fingerprint VARCHAR(64) NOT NULL,
    target_branch VARCHAR(255) NOT NULL,
    status VARCHAR(32) NOT NULL CHECK (status IN ('QUEUED')),
    correlation_id VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_version_export_idempotency
        UNIQUE (tenant_id, document_version_id, requested_by_identity_id, idempotency_key)
);

ALTER TABLE document.approval_assignments ENABLE ROW LEVEL SECURITY;
ALTER TABLE document.approval_assignments FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS approval_assignments_tenant ON document.approval_assignments;
CREATE POLICY approval_assignments_tenant ON document.approval_assignments
    FOR ALL TO ld_s04_app
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID);
REVOKE ALL ON document.approval_assignments FROM ld_s04_app;
GRANT SELECT, INSERT, UPDATE ON document.approval_assignments TO ld_s04_app;

ALTER TABLE document.version_exports ENABLE ROW LEVEL SECURITY;
ALTER TABLE document.version_exports FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS version_exports_tenant ON document.version_exports;
CREATE POLICY version_exports_tenant ON document.version_exports
    FOR ALL TO ld_s04_app
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID);
REVOKE ALL ON document.version_exports FROM ld_s04_app;
-- Exports are append-only from S04's side: no UPDATE or DELETE grant.
GRANT SELECT, INSERT ON document.version_exports TO ld_s04_app;
