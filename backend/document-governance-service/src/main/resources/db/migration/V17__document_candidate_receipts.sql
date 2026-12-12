CREATE TABLE document.document_candidate_receipts (
    tenant_id UUID NOT NULL,
    workspace_id UUID NOT NULL,
    repository_connection_id UUID NOT NULL,
    operation_id UUID NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_fingerprint CHAR(64) NOT NULL CHECK (request_fingerprint ~ '^[0-9a-f]{64}$'),
    document_id UUID NOT NULL,
    published_version_id UUID NOT NULL,
    draft_version_id UUID NOT NULL,
    target_ref VARCHAR(255) NOT NULL,
    source_head_sha CHAR(40) NOT NULL CHECK (source_head_sha ~ '^[0-9a-f]{40}$'),
    target_generation BIGINT NOT NULL CHECK (target_generation > 0),
    execution_id UUID NOT NULL,
    confidence_band VARCHAR(6) NOT NULL CHECK (confidence_band IN ('HIGH', 'MEDIUM')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),
    PRIMARY KEY (tenant_id, workspace_id, repository_connection_id, operation_id),
    UNIQUE (tenant_id, workspace_id, repository_connection_id, idempotency_key),
    UNIQUE (tenant_id, workspace_id, repository_connection_id, document_id, target_ref, source_head_sha, target_generation),
    UNIQUE (tenant_id, draft_version_id),
    FOREIGN KEY (tenant_id, document_id, draft_version_id)
        REFERENCES document.document_versions (tenant_id, document_id, document_version_id),
    FOREIGN KEY (tenant_id, document_id, published_version_id)
        REFERENCES document.document_versions (tenant_id, document_id, document_version_id)
);
ALTER TABLE document.document_candidate_receipts ENABLE ROW LEVEL SECURITY;
ALTER TABLE document.document_candidate_receipts FORCE ROW LEVEL SECURITY;
CREATE POLICY document_candidate_receipts_scope ON document.document_candidate_receipts TO ld_s04_app
    USING (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid
       AND workspace_id = nullif(current_setting('app.candidate_workspace_id', true), '')::uuid
       AND repository_connection_id = nullif(current_setting('app.candidate_repository_id', true), '')::uuid);
GRANT SELECT, INSERT ON document.document_candidate_receipts TO ld_s04_app;
