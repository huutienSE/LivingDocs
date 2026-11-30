-- LIV-API-124/125: additive Manager approval persistence. Do not edit V1-V4.

ALTER TABLE document.approval_decisions
    ADD COLUMN idempotency_key VARCHAR(128),
    ADD COLUMN expected_revision BIGINT CHECK (expected_revision IS NULL OR expected_revision >= 0),
    ADD COLUMN resulting_revision BIGINT CHECK (resulting_revision IS NULL OR resulting_revision > 0),
    ADD COLUMN from_state VARCHAR(32),
    ADD COLUMN from_stage VARCHAR(32),
    ADD COLUMN resulting_state VARCHAR(32),
    ADD COLUMN resulting_stage VARCHAR(32),
    ADD COLUMN source_evidence_ref VARCHAR(128),
    ADD COLUMN correlation_id VARCHAR(128),
    ADD COLUMN response_snapshot JSONB,
    ADD CONSTRAINT ck_approval_decisions_idempotency_key
        CHECK (idempotency_key IS NULL OR idempotency_key ~ '^[A-Za-z0-9._:-]{1,128}$'),
    ADD CONSTRAINT ck_approval_decisions_snapshot
        CHECK (response_snapshot IS NULL OR jsonb_typeof(response_snapshot) = 'object'),
    ADD CONSTRAINT uq_approval_decisions_idempotency
        UNIQUE (tenant_id, document_version_id, approver_identity_id, idempotency_key),
    ADD CONSTRAINT uq_approval_decisions_resulting_revision
        UNIQUE (tenant_id, document_version_id, resulting_revision);

CREATE TABLE document.outbox_events (
    outbox_event_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    document_version_id UUID NOT NULL,
    aggregate_type VARCHAR(64) NOT NULL,
    aggregate_id UUID NOT NULL,
    event_type VARCHAR(128) NOT NULL,
    partition_key VARCHAR(128) NOT NULL,
    payload JSONB NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    created_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ,
    CONSTRAINT fk_outbox_events_version
        FOREIGN KEY (tenant_id, document_version_id)
            REFERENCES document.document_versions (tenant_id, document_version_id)
            ON DELETE RESTRICT
);

CREATE INDEX idx_outbox_events_unpublished
    ON document.outbox_events (tenant_id, created_at)
    WHERE published_at IS NULL;

ALTER TABLE document.outbox_events ENABLE ROW LEVEL SECURITY;

CREATE POLICY outbox_events_tenant_isolation
ON document.outbox_events
FOR ALL TO ld_s04_app
USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID)
WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID);

-- Outbox rows are inserted in the decision transaction; a relay sets published_at later.
GRANT SELECT, INSERT, UPDATE ON document.outbox_events TO ld_s04_app;
