-- LIV-124 PR4 | S02 - Durable Webhook Admission, Occurrence Ledger & Transactional Outbox
-- Schema owner: ld_s02_migrator
-- Runtime role: ld_s02_app

-- 1. Harden existing webhook_deliveries with FORCE ROW LEVEL SECURITY
ALTER TABLE repository.webhook_deliveries FORCE ROW LEVEL SECURITY;

-- 2. Authoritative webhook occurrence ledger (append-only, tenant-scoped)
CREATE TABLE repository.webhook_occurrences (
    occurrence_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL,
    workspace_id UUID NOT NULL,
    repository_connection_id UUID NOT NULL,
    delivery_id UUID NOT NULL,
    target_kind VARCHAR(32) NOT NULL,
    target_ref VARCHAR(512) NOT NULL,
    target_generation BIGINT NOT NULL,
    processing_mode VARCHAR(32),
    comparison_kind VARCHAR(32),
    base_sha VARCHAR(40),
    head_sha VARCHAR(40),
    semantic_fingerprint VARCHAR(64),
    logical_occurrence_key VARCHAR(64) NOT NULL,
    disposition VARCHAR(32) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT ck_webhook_occurrences_generation
        CHECK (target_generation > 0),

    CONSTRAINT ck_webhook_occurrences_disposition
        CHECK (disposition IN ('OUTBOX_ENQUEUED', 'LIFECYCLE_INVALIDATED')),

    CONSTRAINT ck_webhook_occurrences_target_kind
        CHECK (target_kind IN ('TRACKED_BRANCH', 'PULL_REQUEST')),

    CONSTRAINT ck_webhook_occurrences_non_empty
        CHECK (BTRIM(target_ref) <> '' AND BTRIM(logical_occurrence_key) <> ''),

    CONSTRAINT uq_webhook_occurrences_tenant_id
        UNIQUE (tenant_id, occurrence_id),

    CONSTRAINT uq_webhook_occurrences_logical_key
        UNIQUE (tenant_id, repository_connection_id, logical_occurrence_key),

    CONSTRAINT fk_webhook_occurrences_repository
        FOREIGN KEY (tenant_id, repository_connection_id)
            REFERENCES repository.repository_connections (tenant_id, repository_connection_id)
            ON DELETE RESTRICT,

    CONSTRAINT fk_webhook_occurrences_delivery
        FOREIGN KEY (tenant_id, delivery_id)
            REFERENCES repository.webhook_deliveries (tenant_id, delivery_id)
            ON DELETE RESTRICT
);

CREATE INDEX ix_webhook_occurrences_delivery
    ON repository.webhook_occurrences (tenant_id, delivery_id);

ALTER TABLE repository.webhook_occurrences ENABLE ROW LEVEL SECURITY;
ALTER TABLE repository.webhook_occurrences FORCE ROW LEVEL SECURITY;

CREATE POLICY webhook_occurrences_tenant_isolation
ON repository.webhook_occurrences
FOR ALL TO ld_s02_app
USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID)
WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID);

GRANT SELECT, INSERT ON repository.webhook_occurrences TO ld_s02_app;

-- 3. Transactional Outbox for C1 RepositorySourceChanged v1
CREATE TABLE repository.repository_event_outbox (
    outbox_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    event_id UUID NOT NULL UNIQUE,
    tenant_id UUID NOT NULL,
    workspace_id UUID NOT NULL,
    repository_connection_id UUID NOT NULL,
    occurrence_id UUID NOT NULL,
    delivery_id UUID NOT NULL,
    correlation_id UUID NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    schema_version INTEGER NOT NULL,
    topic VARCHAR(255) NOT NULL,
    partition_key VARCHAR(128) NOT NULL,
    semantic_fingerprint VARCHAR(64) NOT NULL,
    logical_occurrence_key VARCHAR(64) NOT NULL,
    payload JSONB NOT NULL,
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

    CONSTRAINT ck_repo_event_outbox_type
        CHECK (event_type = 'RepositorySourceChanged'),

    CONSTRAINT ck_repo_event_outbox_schema_version
        CHECK (schema_version = 1),

    CONSTRAINT ck_repo_event_outbox_topic
        CHECK (BTRIM(topic) <> ''),

    CONSTRAINT ck_repo_event_outbox_partition_key
        CHECK (BTRIM(partition_key) <> ''),

    CONSTRAINT ck_repo_event_outbox_payload_object
        CHECK (jsonb_typeof(payload) = 'object'),

    CONSTRAINT ck_repo_event_outbox_status
        CHECK (status IN ('PENDING', 'IN_PROGRESS', 'PUBLISHED', 'DEAD')),

    CONSTRAINT ck_repo_event_outbox_attempts
        CHECK (attempt_count >= 0 AND max_attempts > 0),

    CONSTRAINT uq_repo_event_outbox_occurrence
        UNIQUE (tenant_id, occurrence_id),

    CONSTRAINT fk_repo_event_outbox_occurrence
        FOREIGN KEY (tenant_id, occurrence_id)
            REFERENCES repository.webhook_occurrences (tenant_id, occurrence_id)
            ON DELETE RESTRICT,

    CONSTRAINT fk_repo_event_outbox_delivery
        FOREIGN KEY (tenant_id, delivery_id)
            REFERENCES repository.webhook_deliveries (tenant_id, delivery_id)
            ON DELETE RESTRICT,

    CONSTRAINT fk_repo_event_outbox_repository
        FOREIGN KEY (tenant_id, repository_connection_id)
            REFERENCES repository.repository_connections (tenant_id, repository_connection_id)
            ON DELETE RESTRICT
);

CREATE INDEX ix_repo_event_outbox_pending
    ON repository.repository_event_outbox (next_attempt_at, created_at, outbox_id)
    WHERE status = 'PENDING';

CREATE INDEX ix_repo_event_outbox_lease
    ON repository.repository_event_outbox (lease_expires_at, outbox_id)
    WHERE status = 'IN_PROGRESS';

-- Immutable event envelope/payload guard: retries must reuse exact eventId and payload
CREATE FUNCTION repository.enforce_repository_event_outbox_immutability()
RETURNS trigger LANGUAGE plpgsql SET search_path = pg_catalog AS $$
BEGIN
    IF NEW.outbox_id IS DISTINCT FROM OLD.outbox_id
       OR NEW.event_id IS DISTINCT FROM OLD.event_id
       OR NEW.tenant_id IS DISTINCT FROM OLD.tenant_id
       OR NEW.workspace_id IS DISTINCT FROM OLD.workspace_id
       OR NEW.repository_connection_id IS DISTINCT FROM OLD.repository_connection_id
       OR NEW.occurrence_id IS DISTINCT FROM OLD.occurrence_id
       OR NEW.delivery_id IS DISTINCT FROM OLD.delivery_id
       OR NEW.correlation_id IS DISTINCT FROM OLD.correlation_id
       OR NEW.event_type IS DISTINCT FROM OLD.event_type
       OR NEW.schema_version IS DISTINCT FROM OLD.schema_version
       OR NEW.topic IS DISTINCT FROM OLD.topic
       OR NEW.partition_key IS DISTINCT FROM OLD.partition_key
       OR NEW.semantic_fingerprint IS DISTINCT FROM OLD.semantic_fingerprint
       OR NEW.logical_occurrence_key IS DISTINCT FROM OLD.logical_occurrence_key
       OR NEW.payload IS DISTINCT FROM OLD.payload
       OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'repository_event_outbox immutable fields cannot be modified';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_repo_event_outbox_immutable
    BEFORE UPDATE ON repository.repository_event_outbox
    FOR EACH ROW EXECUTE FUNCTION repository.enforce_repository_event_outbox_immutability();

ALTER TABLE repository.repository_event_outbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE repository.repository_event_outbox FORCE ROW LEVEL SECURITY;

-- Runtime role can only read/insert its own tenant's outbox rows; relay transitions go through SECURITY DEFINER functions
CREATE POLICY repo_event_outbox_tenant_isolation
ON repository.repository_event_outbox
FOR ALL TO ld_s02_app
USING (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID)
WITH CHECK (tenant_id = NULLIF(current_setting('app.tenant_id', true), '')::UUID);

GRANT SELECT, INSERT ON repository.repository_event_outbox TO ld_s02_app;

-- Narrow policies for migrator role used by SECURITY DEFINER relay functions under FORCE RLS.
-- PostgreSQL also applies SELECT policies to the post-UPDATE row, so SELECT must admit terminal states.
CREATE POLICY repo_event_outbox_relay_select
ON repository.repository_event_outbox
FOR SELECT TO ld_s02_migrator
USING (status IN ('PENDING', 'IN_PROGRESS', 'PUBLISHED', 'DEAD'));

CREATE POLICY repo_event_outbox_relay_update
ON repository.repository_event_outbox
FOR UPDATE TO ld_s02_migrator
USING (status IN ('PENDING', 'IN_PROGRESS'))
WITH CHECK (status IN ('PENDING', 'IN_PROGRESS', 'PUBLISHED', 'DEAD'));

CREATE FUNCTION repository.claim_repository_event_outbox(
    p_worker_id VARCHAR,
    p_batch_size INTEGER,
    p_lease_seconds INTEGER
)
RETURNS TABLE (
    outbox_id UUID,
    event_id UUID,
    tenant_id UUID,
    correlation_id UUID,
    schema_version INTEGER,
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
    UPDATE repository.repository_event_outbox o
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
        FROM repository.repository_event_outbox o
        WHERE ((o.status = 'PENDING' AND o.next_attempt_at <= statement_timestamp())
            OR (o.status = 'IN_PROGRESS' AND o.lease_expires_at <= statement_timestamp()))
          AND o.attempt_count < o.max_attempts
        ORDER BY o.next_attempt_at, o.created_at, o.outbox_id
        LIMIT v_limit
        FOR UPDATE SKIP LOCKED
    ),
    claimed AS (
        UPDATE repository.repository_event_outbox o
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

CREATE FUNCTION repository.complete_repository_event_outbox(
    p_outbox_id UUID,
    p_lease_token UUID,
    p_kafka_partition INTEGER,
    p_kafka_offset BIGINT
)
RETURNS BOOLEAN
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog AS $$
BEGIN
    UPDATE repository.repository_event_outbox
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
      AND lease_token = p_lease_token;
    RETURN FOUND;
END;
$$;

CREATE FUNCTION repository.fail_repository_event_outbox(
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
    UPDATE repository.repository_event_outbox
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
      AND lease_token = p_lease_token
    RETURNING status INTO v_status;
    RETURN v_status;
END;
$$;

ALTER FUNCTION repository.claim_repository_event_outbox(VARCHAR, INTEGER, INTEGER) OWNER TO ld_s02_migrator;
ALTER FUNCTION repository.complete_repository_event_outbox(UUID, UUID, INTEGER, BIGINT) OWNER TO ld_s02_migrator;
ALTER FUNCTION repository.fail_repository_event_outbox(UUID, UUID, BOOLEAN, TIMESTAMPTZ, VARCHAR, VARCHAR) OWNER TO ld_s02_migrator;

REVOKE ALL ON FUNCTION repository.claim_repository_event_outbox(VARCHAR, INTEGER, INTEGER) FROM PUBLIC;
REVOKE ALL ON FUNCTION repository.complete_repository_event_outbox(UUID, UUID, INTEGER, BIGINT) FROM PUBLIC;
REVOKE ALL ON FUNCTION repository.fail_repository_event_outbox(UUID, UUID, BOOLEAN, TIMESTAMPTZ, VARCHAR, VARCHAR) FROM PUBLIC;

GRANT EXECUTE ON FUNCTION repository.claim_repository_event_outbox(VARCHAR, INTEGER, INTEGER) TO ld_s02_app;
GRANT EXECUTE ON FUNCTION repository.complete_repository_event_outbox(UUID, UUID, INTEGER, BIGINT) TO ld_s02_app;
GRANT EXECUTE ON FUNCTION repository.fail_repository_event_outbox(UUID, UUID, BOOLEAN, TIMESTAMPTZ, VARCHAR, VARCHAR) TO ld_s02_app;
