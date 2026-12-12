-- Additive LIV-164 API-100 migration. Keep V1-V7 unchanged.
ALTER TABLE document.document_audits
    ALTER COLUMN document_version_id DROP NOT NULL,
    ALTER COLUMN new_state DROP NOT NULL;

ALTER TABLE document.document_audits
    DROP CONSTRAINT ck_document_audits_new_state;

ALTER TABLE document.document_audits
    ADD CONSTRAINT ck_document_audits_new_state
        CHECK (
            new_state IS NULL
                OR new_state IN (
                    'DRAFT',
                    'IN_REVIEW',
                    'APPROVED',
                    'PUBLISHED',
                    'NEEDS_REVALIDATION',
                    'REJECTED',
                    'SUPERSEDED'
                )
        );

ALTER TABLE document.document_audits
    ADD CONSTRAINT ck_document_audits_action_scope
        CHECK (
            (action = 'DOCUMENT_CREATED' AND document_version_id IS NULL AND previous_state IS NULL AND new_state IS NULL)
                OR (action <> 'DOCUMENT_CREATED' AND document_version_id IS NOT NULL AND new_state IS NOT NULL)
        );

ALTER TABLE document.document_audits
    ADD CONSTRAINT fk_document_audits_document
        FOREIGN KEY (tenant_id, document_id)
            REFERENCES document.documents (tenant_id, document_id)
            ON DELETE RESTRICT;

CREATE TABLE document.document_creation_receipts (
    receipt_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    workspace_id UUID NOT NULL,
    actor_identity_id UUID NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL CHECK (idempotency_key ~ '^[A-Za-z0-9._:-]{1,128}$'),
    document_id UUID NOT NULL,
    collection_id UUID NOT NULL,
    repository_connection_id UUID NOT NULL,
    normalized_title VARCHAR(500) NOT NULL CHECK (BTRIM(normalized_title) <> ''),
    response_snapshot JSONB NOT NULL CHECK (jsonb_typeof(response_snapshot) = 'object'),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT uq_document_creation_receipts_scope
        UNIQUE (tenant_id, actor_identity_id, workspace_id, idempotency_key),
    CONSTRAINT fk_document_creation_receipts_document
        FOREIGN KEY (tenant_id, document_id)
            REFERENCES document.documents (tenant_id, document_id)
            ON DELETE RESTRICT,
    CONSTRAINT fk_document_creation_receipts_collection
        FOREIGN KEY (tenant_id, collection_id)
            REFERENCES document.document_collections (tenant_id, collection_id)
            ON DELETE RESTRICT
);

ALTER TABLE document.document_creation_receipts ENABLE ROW LEVEL SECURITY;

CREATE POLICY document_creation_receipts_tenant_isolation
    ON document.document_creation_receipts
    FOR ALL TO ld_s04_app
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID);

GRANT SELECT, INSERT ON document.document_creation_receipts TO ld_s04_app;
