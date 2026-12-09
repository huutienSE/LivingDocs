-- C2: explicit document-to-source links, owned only by S04.
CREATE TABLE document.source_links (
    source_link_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    document_id UUID NOT NULL,
    document_version_id UUID NOT NULL,
    repository_connection_id UUID NOT NULL,
    source_path VARCHAR(1024) NOT NULL,
    symbol VARCHAR(255),
    section_ref VARCHAR(255),
    created_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),
    CONSTRAINT fk_source_links_document FOREIGN KEY (tenant_id, document_id)
        REFERENCES document.documents (tenant_id, document_id) ON DELETE RESTRICT,
    CONSTRAINT fk_source_links_version FOREIGN KEY (tenant_id, document_id, document_version_id)
        REFERENCES document.document_versions (tenant_id, document_id, document_version_id) ON DELETE RESTRICT,
    CONSTRAINT ck_source_links_path CHECK (btrim(source_path) <> ''),
    CONSTRAINT uq_source_links UNIQUE NULLS NOT DISTINCT
        (tenant_id, document_id, source_path, symbol, section_ref)
);
CREATE INDEX idx_source_links_reverse ON document.source_links
    (tenant_id, repository_connection_id, source_path);
ALTER TABLE document.source_links ENABLE ROW LEVEL SECURITY;
ALTER TABLE document.source_links FORCE ROW LEVEL SECURITY;
CREATE POLICY source_links_tenant_isolation ON document.source_links
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID);
GRANT SELECT, INSERT, DELETE ON document.source_links TO ld_s04_app;

-- Preserve V8's versioned actions while allowing a document-level mapping audit.
ALTER TABLE document.document_audits DROP CONSTRAINT ck_document_audits_action_scope;
ALTER TABLE document.document_audits ADD CONSTRAINT ck_document_audits_action_scope CHECK (
    (action IN ('DOCUMENT_CREATED', 'SOURCE_LINKS_REPLACED')
        AND document_version_id IS NULL AND previous_state IS NULL AND new_state IS NULL)
    OR (action NOT IN ('DOCUMENT_CREATED', 'SOURCE_LINKS_REPLACED')
        AND document_version_id IS NOT NULL AND new_state IS NOT NULL)
);
