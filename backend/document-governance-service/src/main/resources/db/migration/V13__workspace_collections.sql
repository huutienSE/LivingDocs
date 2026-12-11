-- Local databases that ran the Collection preview may already have these objects.
CREATE UNIQUE INDEX IF NOT EXISTS uq_active_collection_workspace_name
    ON document.document_collections (tenant_id, workspace_id, lower(btrim(name)))
    WHERE status = 'ACTIVE' AND archived_at IS NULL;

CREATE TABLE IF NOT EXISTS document.collection_audits (
    audit_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    workspace_id UUID NOT NULL,
    collection_id UUID NOT NULL,
    actor_identity_id UUID NOT NULL,
    action VARCHAR(32) NOT NULL CHECK (action = 'COLLECTION_CREATED'),
    correlation_id VARCHAR(64) NOT NULL,
    decision_id UUID NOT NULL,
    authz_revision BIGINT NOT NULL CHECK (authz_revision >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_collection_creation_audit UNIQUE (tenant_id, collection_id),
    CONSTRAINT fk_collection_creation_audit FOREIGN KEY (tenant_id, collection_id)
        REFERENCES document.document_collections (tenant_id, collection_id) ON DELETE RESTRICT
);

ALTER TABLE document.collection_audits ENABLE ROW LEVEL SECURITY;
ALTER TABLE document.collection_audits FORCE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS collection_audits_insert ON document.collection_audits;
CREATE POLICY collection_audits_insert ON document.collection_audits
    FOR INSERT TO ld_s04_app
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID);
REVOKE ALL ON document.collection_audits FROM ld_s04_app;
GRANT INSERT ON document.collection_audits TO ld_s04_app;
