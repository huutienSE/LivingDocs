-- A document is the ordering aggregate. Version revisions are independent optimistic locks.
CREATE TABLE intelligence.document_event_inbox (
    tenant_id UUID NOT NULL,
    event_id UUID NOT NULL,
    workspace_id UUID NOT NULL,
    repository_connection_id UUID NOT NULL,
    document_id UUID NOT NULL,
    document_version_id UUID NOT NULL,
    aggregate_revision BIGINT NOT NULL CHECK (aggregate_revision > 0),
    bound_source_sha VARCHAR(40) NOT NULL CHECK (bound_source_sha ~ '^[0-9a-f]{40}$'),
    correlation_id VARCHAR(128) NOT NULL,
    payload_sha256 CHAR(64) NOT NULL CHECK (payload_sha256 ~ '^[0-9a-f]{64}$'),
    status VARCHAR(16) NOT NULL CHECK (status IN ('PROCESSED', 'IGNORED')),
    resolution_outcome VARCHAR(32) NOT NULL CHECK (resolution_outcome IN
        ('PASS', 'NO_MATCH', 'OUT_OF_ORDER', 'DENIED', 'STALE', 'INCONCLUSIVE')),
    processed_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (tenant_id, event_id)
);
CREATE INDEX ix_document_event_high_water
    ON intelligence.document_event_inbox (tenant_id, document_id, aggregate_revision DESC);

ALTER TABLE intelligence.document_event_inbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE intelligence.document_event_inbox FORCE ROW LEVEL SECURITY;
CREATE POLICY document_event_tenant ON intelligence.document_event_inbox TO ld_s03_app
    USING (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
GRANT SELECT, INSERT ON intelligence.document_event_inbox TO ld_s03_app;

-- Untrusted bytes cannot provide a tenant. Store only broker coordinates, hash and reason.
CREATE TABLE intelligence.document_event_quarantine (
    topic VARCHAR(249) NOT NULL,
    partition_number INTEGER NOT NULL CHECK (partition_number >= 0),
    record_offset BIGINT NOT NULL CHECK (record_offset >= 0),
    payload_sha256 CHAR(64) NOT NULL CHECK (payload_sha256 ~ '^[0-9a-f]{64}$'),
    error_code VARCHAR(48) NOT NULL CHECK (error_code IN
        ('SIZE', 'ENCODING', 'SCHEMA', 'KEY', 'HEADERS', 'EVENT_ID_CONFLICT')),
    quarantined_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (topic, partition_number, record_offset)
);
ALTER TABLE intelligence.document_event_quarantine ENABLE ROW LEVEL SECURITY;
ALTER TABLE intelligence.document_event_quarantine FORCE ROW LEVEL SECURITY;
CREATE POLICY document_quarantine_writer ON intelligence.document_event_quarantine
    FOR INSERT TO ld_s03_migrator WITH CHECK (true);
CREATE POLICY document_quarantine_operator ON intelligence.document_event_quarantine
    FOR SELECT TO ld_s03_migrator USING (true);

CREATE FUNCTION intelligence.quarantine_document_event(text, integer, bigint, text, text)
RETURNS void LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog AS $$
    INSERT INTO intelligence.document_event_quarantine
        (topic, partition_number, record_offset, payload_sha256, error_code)
    VALUES ($1, $2, $3, $4, $5) ON CONFLICT DO NOTHING;
$$;
REVOKE ALL ON FUNCTION intelligence.quarantine_document_event(text, integer, bigint, text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION intelligence.quarantine_document_event(text, integer, bigint, text, text) TO ld_s03_app;

ALTER TABLE intelligence.drift_evidence
    ALTER COLUMN finding_id DROP NOT NULL,
    ADD COLUMN resolution_event_id UUID,
    DROP CONSTRAINT ck_drift_evidence_obs_kind,
    ADD CONSTRAINT ck_drift_evidence_obs_kind CHECK (observation_kind IN
        ('MISMATCH_DETECTED', 'MISMATCH_ANALYZED', 'CONSISTENCY_REVERTED', 'DOCUMENT_PUBLISHED_RESOLVED')),
    ADD CONSTRAINT ck_drift_evidence_finding_or_resolution CHECK (
        (observation_kind = 'DOCUMENT_PUBLISHED_RESOLVED' AND finding_id IS NULL AND resolution_event_id IS NOT NULL)
        OR (observation_kind <> 'DOCUMENT_PUBLISHED_RESOLVED' AND finding_id IS NOT NULL AND resolution_event_id IS NULL)
    ),
    ADD CONSTRAINT fk_resolution_document_event FOREIGN KEY (tenant_id, resolution_event_id)
        REFERENCES intelligence.document_event_inbox (tenant_id, event_id);

CREATE UNIQUE INDEX uq_drift_evidence_resolution_event
    ON intelligence.drift_evidence (tenant_id, drift_issue_id, resolution_event_id)
    WHERE resolution_event_id IS NOT NULL;
