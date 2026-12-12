-- Historical records lack proof and cannot extend a Manager Final Approval.
ALTER TABLE document.revalidation_records
    ADD COLUMN prior_revision BIGINT,
    ADD COLUMN resulting_revision BIGINT,
    ADD COLUMN previous_source_sha VARCHAR(40),
    ADD COLUMN evaluated_head_sha VARCHAR(40),
    ADD COLUMN evidence_status VARCHAR(16),
    ADD COLUMN source_receipt JSONB,
    ADD COLUMN checkpoint_audit_id UUID,
    ADD COLUMN content_revision_id UUID,
    ADD FOREIGN KEY (tenant_id, checkpoint_audit_id) REFERENCES document.document_audits (tenant_id, document_audit_id),
    ADD FOREIGN KEY (tenant_id, content_revision_id) REFERENCES document.content_revisions (tenant_id, content_revision_id),
    ADD CONSTRAINT ck_revalidation_proof CHECK ((
        prior_revision >= 0 AND resulting_revision = prior_revision +
            CASE WHEN outcome='NO_RELEVANT_IMPACT' THEN 1 ELSE 0 END
        AND previous_source_sha ~ '^[0-9a-fA-F]{40}$'
        AND evaluated_head_sha ~ '^[0-9a-f]{40}$'
        AND evidence_status = 'VERIFIED'
        AND checkpoint_audit_id IS NOT NULL
        AND (prior_stage <> 'APPROVED' OR content_revision_id IS NOT NULL)
        AND source_receipt->>'validationId' = validation_id::text
        AND source_receipt->>'versionId' = document_version_id::text
        AND source_receipt->>'tenantId' = tenant_id::text
        AND source_receipt->>'versionRevision' = prior_revision::text
        AND lower(source_receipt->>'validatedHeadSha') = evaluated_head_sha
    ) IS TRUE) NOT VALID;
ALTER TABLE document.revalidation_records FORCE ROW LEVEL SECURITY;
CREATE UNIQUE INDEX uq_revalidation_restored_revision ON document.revalidation_records
    (tenant_id, document_version_id, resulting_revision) WHERE outcome='NO_RELEVANT_IMPACT';

-- Atomic UPSERT serializes publications of different versions of the same document.
-- The counter survives outbox retention and rolls back with the publish transaction.
CREATE TABLE document.publication_revisions (
    tenant_id UUID NOT NULL,
    document_id UUID NOT NULL,
    aggregate_revision BIGINT NOT NULL CHECK (aggregate_revision > 0),
    PRIMARY KEY (tenant_id, document_id),
    FOREIGN KEY (tenant_id, document_id) REFERENCES document.documents (tenant_id, document_id)
);
ALTER TABLE document.publication_revisions ENABLE ROW LEVEL SECURITY;
ALTER TABLE document.publication_revisions FORCE ROW LEVEL SECURITY;
CREATE POLICY publication_revisions_tenant ON document.publication_revisions TO ld_s04_app
    USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID)
    WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID);
GRANT SELECT, INSERT, UPDATE (aggregate_revision) ON document.publication_revisions TO ld_s04_app;

CREATE TABLE document.outbox_events (
    outbox_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    event_id UUID NOT NULL UNIQUE,
    tenant_id UUID NOT NULL,
    workspace_id UUID NOT NULL,
    repository_connection_id UUID NOT NULL,
    document_id UUID NOT NULL,
    document_version_id UUID NOT NULL,
    aggregate_revision BIGINT NOT NULL CHECK (aggregate_revision > 0),
    correlation_id VARCHAR(128) NOT NULL,
    event_type VARCHAR(64) NOT NULL DEFAULT 'DOCUMENT_PUBLISHED' CHECK (event_type='DOCUMENT_PUBLISHED'),
    schema_version VARCHAR(16) NOT NULL CHECK (schema_version='1.0'),
    topic VARCHAR(249) NOT NULL CHECK (btrim(topic) <> ''),
    partition_key VARCHAR(67) NOT NULL CHECK (partition_key ~ '^v1:[0-9a-f]{64}$'),
    payload JSONB NOT NULL CHECK (jsonb_typeof(payload)='object'),
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    attempt_count INTEGER NOT NULL DEFAULT 0,
    max_attempts INTEGER NOT NULL DEFAULT 20,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    lease_owner VARCHAR(128),
    lease_token UUID,
    lease_expires_at TIMESTAMPTZ,
    kafka_partition INTEGER,
    kafka_offset BIGINT,
    last_error_code VARCHAR(64),
    last_error_message VARCHAR(512),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMPTZ,
    dead_lettered_at TIMESTAMPTZ,

    CHECK (status IN ('PENDING','IN_PROGRESS','PUBLISHED','DEAD')),
    CHECK (attempt_count >= 0 AND max_attempts > 0),
    UNIQUE (tenant_id, document_id, aggregate_revision),
    UNIQUE (tenant_id, document_version_id),
    FOREIGN KEY (tenant_id, document_id, document_version_id)
        REFERENCES document.document_versions (tenant_id, document_id, document_version_id)
);

CREATE INDEX ix_document_outbox_pending
    ON document.outbox_events (next_attempt_at, created_at, outbox_id)
    WHERE status = 'PENDING';

CREATE INDEX ix_document_outbox_lease
    ON document.outbox_events (lease_expires_at, outbox_id)
    WHERE status = 'IN_PROGRESS';

-- Immutable event envelope/payload guard: retries must reuse exact eventId and payload
CREATE FUNCTION document.enforce_document_outbox_immutability()
RETURNS trigger LANGUAGE plpgsql SET search_path = pg_catalog AS $$
BEGIN
    IF NEW.outbox_id IS DISTINCT FROM OLD.outbox_id
       OR NEW.event_id IS DISTINCT FROM OLD.event_id
       OR NEW.tenant_id IS DISTINCT FROM OLD.tenant_id
       OR NEW.workspace_id IS DISTINCT FROM OLD.workspace_id
       OR NEW.repository_connection_id IS DISTINCT FROM OLD.repository_connection_id
       OR NEW.document_id IS DISTINCT FROM OLD.document_id
       OR NEW.document_version_id IS DISTINCT FROM OLD.document_version_id
       OR NEW.correlation_id IS DISTINCT FROM OLD.correlation_id
       OR NEW.event_type IS DISTINCT FROM OLD.event_type
       OR NEW.schema_version IS DISTINCT FROM OLD.schema_version
       OR NEW.topic IS DISTINCT FROM OLD.topic
       OR NEW.partition_key IS DISTINCT FROM OLD.partition_key
       OR NEW.aggregate_revision IS DISTINCT FROM OLD.aggregate_revision
       OR NEW.payload IS DISTINCT FROM OLD.payload
       OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'document_outbox immutable fields cannot be modified';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_document_outbox_immutable
    BEFORE UPDATE ON document.outbox_events
    FOR EACH ROW EXECUTE FUNCTION document.enforce_document_outbox_immutability();

ALTER TABLE document.outbox_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE document.outbox_events FORCE ROW LEVEL SECURITY;

-- Runtime role can only read/insert its own tenant's outbox rows; relay transitions go through SECURITY DEFINER functions
CREATE POLICY document_outbox_tenant_isolation
ON document.outbox_events
FOR ALL TO ld_s04_app
USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID)
WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID);

GRANT SELECT, INSERT ON document.outbox_events TO ld_s04_app;

-- Narrow policies for migrator role used by SECURITY DEFINER relay functions under FORCE RLS.
-- PostgreSQL also applies SELECT policies to the post-UPDATE row, so SELECT must admit terminal states.
CREATE POLICY document_outbox_relay_select
ON document.outbox_events
FOR SELECT TO ld_s04_migrator
USING (status IN ('PENDING', 'IN_PROGRESS', 'PUBLISHED', 'DEAD'));

CREATE POLICY document_outbox_relay_update
ON document.outbox_events
FOR UPDATE TO ld_s04_migrator
USING (status IN ('PENDING', 'IN_PROGRESS'))
WITH CHECK (status IN ('PENDING', 'IN_PROGRESS', 'PUBLISHED', 'DEAD'));

CREATE FUNCTION document.claim_document_outbox_events(
    p_worker_id VARCHAR,
    p_batch_size INTEGER,
    p_lease_seconds INTEGER
)
RETURNS TABLE (
    outbox_id UUID,
    event_id UUID,
    tenant_id UUID,
    correlation_id VARCHAR,
    schema_version VARCHAR,
    topic VARCHAR,
    partition_key VARCHAR,
    payload TEXT,
    attempt_count INTEGER,
    max_attempts INTEGER,
    lease_token UUID
)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    v_limit INTEGER := GREATEST(1, LEAST(COALESCE(p_batch_size, 25), 100));
    v_lease_secs INTEGER := GREATEST(1, COALESCE(p_lease_seconds, 30));
    v_worker_id VARCHAR(128) := LEFT(COALESCE(NULLIF(BTRIM(p_worker_id), ''), 'unknown-worker'), 128);
BEGIN
    UPDATE document.outbox_events o
    SET status = 'DEAD',
        dead_lettered_at = statement_timestamp(),
        lease_owner = NULL,
        lease_token = NULL,
        lease_expires_at = NULL,
        last_error_code = 'LEASE_EXHAUSTED',
        last_error_message = 'Outbox lease expired after reaching max attempts',
        updated_at = statement_timestamp()
    WHERE o.status = 'IN_PROGRESS'
      AND o.lease_expires_at <= statement_timestamp()
      AND o.attempt_count >= o.max_attempts;

    RETURN QUERY
    WITH candidates AS (
        SELECT o.outbox_id
        FROM document.outbox_events o
        WHERE ((o.status = 'PENDING' AND o.next_attempt_at <= statement_timestamp())
            OR (o.status = 'IN_PROGRESS' AND o.lease_expires_at <= statement_timestamp()))
          AND o.attempt_count < o.max_attempts
          AND NOT EXISTS (
              SELECT 1 FROM document.outbox_events earlier
              WHERE earlier.tenant_id=o.tenant_id AND earlier.document_id=o.document_id
                AND earlier.aggregate_revision < o.aggregate_revision
                AND earlier.status IN ('PENDING','IN_PROGRESS')
          )
        ORDER BY o.next_attempt_at, o.created_at, o.outbox_id
        LIMIT v_limit
        FOR UPDATE SKIP LOCKED
    ),
    claimed AS (
        UPDATE document.outbox_events o
        SET status = 'IN_PROGRESS',
            attempt_count = o.attempt_count + 1,
            lease_owner = v_worker_id,
            lease_token = gen_random_uuid(),
            lease_expires_at = statement_timestamp() + make_interval(secs => v_lease_secs),
            updated_at = statement_timestamp()
        FROM candidates c
        WHERE o.outbox_id = c.outbox_id
        RETURNING o.outbox_id, o.event_id, o.tenant_id, o.correlation_id, o.schema_version,
                  o.topic, o.partition_key, o.payload::text, o.attempt_count, o.max_attempts, o.lease_token
    )
    SELECT c.outbox_id, c.event_id, c.tenant_id, c.correlation_id, c.schema_version,
           c.topic, c.partition_key, c.payload, c.attempt_count, c.max_attempts, c.lease_token
    FROM claimed c;
END;
$$;

CREATE FUNCTION document.complete_document_outbox_event(
    p_outbox_id UUID,
    p_lease_token UUID,
    p_kafka_partition INTEGER,
    p_kafka_offset BIGINT
)
RETURNS BOOLEAN
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    UPDATE document.outbox_events
    SET status = 'PUBLISHED',
        published_at = statement_timestamp(),
        kafka_partition = p_kafka_partition,
        kafka_offset = p_kafka_offset,
        lease_owner = NULL,
        lease_token = NULL,
        lease_expires_at = NULL,
        last_error_code = NULL,
        last_error_message = NULL,
        updated_at = statement_timestamp()
    WHERE outbox_id = p_outbox_id
      AND status = 'IN_PROGRESS'
      AND lease_expires_at > statement_timestamp() AND lease_token = p_lease_token;
    RETURN FOUND;
END;
$$;

CREATE FUNCTION document.fail_document_outbox_event(
    p_outbox_id UUID,
    p_lease_token UUID,
    p_retryable BOOLEAN,
    p_next_attempt_at TIMESTAMPTZ,
    p_error_code VARCHAR,
    p_error_message VARCHAR
)
RETURNS VARCHAR
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
DECLARE
    v_status VARCHAR(16);
BEGIN
    UPDATE document.outbox_events
    SET status = CASE WHEN p_retryable AND attempt_count < max_attempts THEN 'PENDING' ELSE 'DEAD' END,
        next_attempt_at = CASE
            WHEN p_retryable AND attempt_count < max_attempts
                THEN COALESCE(p_next_attempt_at, statement_timestamp())
            ELSE next_attempt_at
        END,
        dead_lettered_at = CASE
            WHEN p_retryable AND attempt_count < max_attempts THEN NULL
            ELSE statement_timestamp()
        END,
        lease_owner = NULL,
        lease_token = NULL,
        lease_expires_at = NULL,
        last_error_code = LEFT(COALESCE(p_error_code, 'UNKNOWN'), 64),
        last_error_message = LEFT(COALESCE(p_error_message, 'Publish failed'), 512),
        updated_at = statement_timestamp()
    WHERE outbox_id = p_outbox_id
      AND status = 'IN_PROGRESS'
      AND lease_expires_at > statement_timestamp() AND lease_token = p_lease_token
    RETURNING status INTO v_status;
    RETURN v_status;
END;
$$;

ALTER FUNCTION document.claim_document_outbox_events(VARCHAR, INTEGER, INTEGER) OWNER TO ld_s04_migrator;
ALTER FUNCTION document.complete_document_outbox_event(UUID, UUID, INTEGER, BIGINT) OWNER TO ld_s04_migrator;
ALTER FUNCTION document.fail_document_outbox_event(UUID, UUID, BOOLEAN, TIMESTAMPTZ, VARCHAR, VARCHAR) OWNER TO ld_s04_migrator;

REVOKE ALL ON FUNCTION document.claim_document_outbox_events(VARCHAR, INTEGER, INTEGER) FROM PUBLIC;
REVOKE ALL ON FUNCTION document.complete_document_outbox_event(UUID, UUID, INTEGER, BIGINT) FROM PUBLIC;
REVOKE ALL ON FUNCTION document.fail_document_outbox_event(UUID, UUID, BOOLEAN, TIMESTAMPTZ, VARCHAR, VARCHAR) FROM PUBLIC;

GRANT EXECUTE ON FUNCTION document.claim_document_outbox_events(VARCHAR, INTEGER, INTEGER) TO ld_s04_app;
GRANT EXECUTE ON FUNCTION document.complete_document_outbox_event(UUID, UUID, INTEGER, BIGINT) TO ld_s04_app;
GRANT EXECUTE ON FUNCTION document.fail_document_outbox_event(UUID, UUID, BOOLEAN, TIMESTAMPTZ, VARCHAR, VARCHAR) TO ld_s04_app;
