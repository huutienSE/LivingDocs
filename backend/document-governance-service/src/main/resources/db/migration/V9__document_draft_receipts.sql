CREATE TABLE document.document_draft_receipts (
    document_version_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    document_id UUID NOT NULL,
    actor_identity_id UUID NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL CHECK (idempotency_key ~ '^[A-Za-z0-9._:-]{1,128}$'),
    request_sha256 VARCHAR(64) NOT NULL CHECK (request_sha256 ~ '^[0-9a-f]{64}$'),
    response_snapshot JSONB NOT NULL CHECK (jsonb_typeof(response_snapshot) = 'object'),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_document_draft_receipts_scope
        UNIQUE (tenant_id, document_id, actor_identity_id, idempotency_key),
    CONSTRAINT fk_document_draft_receipts_version
        FOREIGN KEY (tenant_id, document_id, document_version_id)
            REFERENCES document.document_versions (tenant_id, document_id, document_version_id)
            ON DELETE RESTRICT
);

ALTER TABLE document.document_draft_receipts ENABLE ROW LEVEL SECURITY;
CREATE POLICY document_draft_receipts_tenant_isolation
    ON document.document_draft_receipts FOR ALL TO ld_s04_app
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID);

GRANT SELECT, INSERT ON document.document_draft_receipts TO ld_s04_app;
