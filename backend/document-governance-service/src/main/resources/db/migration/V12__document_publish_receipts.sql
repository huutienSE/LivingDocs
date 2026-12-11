ALTER TABLE document.document_versions
    ADD COLUMN published_at timestamptz;

CREATE TABLE document.publish_receipts (
    tenant_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    document_version_id uuid NOT NULL,
    actor_id uuid NOT NULL,
    idempotency_key varchar(128) NOT NULL,
    expected_revision bigint NOT NULL CHECK (expected_revision >= 0),
    result_status integer NOT NULL CHECK (result_status IN (200, 409)),
    response jsonb NOT NULL CHECK (jsonb_typeof(response) = 'object'),
    PRIMARY KEY (tenant_id, workspace_id, document_version_id, actor_id, idempotency_key),
    FOREIGN KEY (tenant_id, document_version_id)
        REFERENCES document.document_versions(tenant_id, document_version_id)
);

ALTER TABLE document.publish_receipts ENABLE ROW LEVEL SECURITY;
ALTER TABLE document.publish_receipts FORCE ROW LEVEL SECURITY;
CREATE POLICY publish_receipts_tenant_scope ON document.publish_receipts
    USING (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
REVOKE ALL ON document.publish_receipts FROM ld_s04_app;
GRANT SELECT, INSERT ON document.publish_receipts TO ld_s04_app;
