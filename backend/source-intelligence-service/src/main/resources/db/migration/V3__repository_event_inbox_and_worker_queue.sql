ALTER TABLE intelligence.analysis_jobs
    DROP CONSTRAINT ck_analysis_jobs_status,
    ALTER COLUMN current_attempt_id DROP NOT NULL,
    ALTER COLUMN lease_expires_at DROP NOT NULL,
    ADD COLUMN event_authority JSONB,
    ADD COLUMN worker_attempt_count INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN worker_next_attempt_at TIMESTAMPTZ,
    ADD CONSTRAINT ck_analysis_jobs_status CHECK (
        status IN ('QUEUED', 'CLAIMED', 'COMPLETED', 'SUPPRESSED', 'FAILED', 'RETRY_PENDING')
    ),
    ADD CONSTRAINT ck_analysis_jobs_claim CHECK (
        (current_attempt_id IS NULL AND lease_expires_at IS NULL
            AND event_authority IS NOT NULL AND status IN ('QUEUED', 'FAILED'))
        OR (btrim(current_attempt_id) <> '' AND current_attempt_id IS NOT NULL
            AND lease_expires_at IS NOT NULL AND status <> 'QUEUED')
    ),
    ADD CONSTRAINT ck_analysis_jobs_worker CHECK (
        worker_attempt_count >= 0
        AND (event_authority IS NULL OR jsonb_typeof(event_authority) = 'object')
    );

ALTER TABLE intelligence.analysis_jobs FORCE ROW LEVEL SECURITY;
CREATE POLICY analysis_jobs_worker_capability ON intelligence.analysis_jobs
    FOR ALL TO ld_s03_migrator USING (event_authority IS NOT NULL)
    WITH CHECK (event_authority IS NOT NULL);

CREATE INDEX idx_analysis_jobs_worker_ready
    ON intelligence.analysis_jobs (worker_next_attempt_at, lease_expires_at, created_at, job_id)
    WHERE event_authority IS NOT NULL AND status IN ('QUEUED', 'CLAIMED', 'RETRY_PENDING');

CREATE TABLE intelligence.repository_event_inbox (
    event_id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    workspace_id UUID NOT NULL,
    repository_connection_id UUID NOT NULL,
    job_id UUID NOT NULL,
    correlation_id UUID NOT NULL,
    delivery_id VARCHAR(128) NOT NULL,
    semantic_fingerprint CHAR(64) NOT NULL,
    logical_occurrence_key CHAR(64) NOT NULL,
    payload_hash CHAR(64) NOT NULL,
    topic VARCHAR(100) NOT NULL CHECK (topic = 'livingdocs.repository.events.v1'),
    partition_number INTEGER NOT NULL CHECK (partition_number >= 0),
    record_offset BIGINT NOT NULL CHECK (record_offset >= 0),
    admitted_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    FOREIGN KEY (tenant_id, job_id)
        REFERENCES intelligence.analysis_jobs (tenant_id, job_id) DEFERRABLE INITIALLY DEFERRED
);

CREATE INDEX idx_repository_event_inbox_job
    ON intelligence.repository_event_inbox (tenant_id, job_id);

ALTER TABLE intelligence.repository_event_inbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE intelligence.repository_event_inbox FORCE ROW LEVEL SECURITY;
CREATE POLICY repository_event_inbox_scope ON intelligence.repository_event_inbox
    FOR ALL TO ld_s03_app
    USING (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid)
    WITH CHECK (tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid);
GRANT SELECT, INSERT ON intelligence.repository_event_inbox TO ld_s03_app;

CREATE TABLE intelligence.repository_event_quarantine (
    topic VARCHAR(100) NOT NULL CHECK (topic = 'livingdocs.repository.events.v1'),
    partition_number INTEGER NOT NULL CHECK (partition_number >= 0),
    record_offset BIGINT NOT NULL CHECK (record_offset >= 0),
    payload_hash CHAR(64) NOT NULL CHECK (payload_hash ~ '^[0-9a-f]{64}$'),
    error_code VARCHAR(48) NOT NULL CHECK (error_code IN (
        'C1_SIZE', 'C1_SCHEMA', 'C1_ENCODING', 'C1_KEY', 'C1_HEADERS',
        'EVENT_ID_CONFLICT', 'OCCURRENCE_CONFLICT'
    )),
    correlation_id UUID,
    quarantined_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (topic, partition_number, record_offset)
);
ALTER TABLE intelligence.repository_event_quarantine ENABLE ROW LEVEL SECURITY;
ALTER TABLE intelligence.repository_event_quarantine FORCE ROW LEVEL SECURITY;
CREATE POLICY repository_event_quarantine_writer ON intelligence.repository_event_quarantine
    FOR INSERT TO ld_s03_migrator WITH CHECK (true);
CREATE POLICY repository_event_quarantine_operator ON intelligence.repository_event_quarantine
    FOR SELECT TO ld_s03_migrator USING (true);

CREATE FUNCTION intelligence.quarantine_repository_event(
    p_topic text, p_partition integer, p_offset bigint, p_hash text, p_error text, p_correlation uuid
) RETURNS void
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog
AS $$
    INSERT INTO intelligence.repository_event_quarantine
        (topic, partition_number, record_offset, payload_hash, error_code, correlation_id)
    VALUES (p_topic, p_partition, p_offset, p_hash, p_error, p_correlation)
    ON CONFLICT DO NOTHING;
$$;
REVOKE ALL ON FUNCTION intelligence.quarantine_repository_event(text, integer, bigint, text, text, uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION intelligence.quarantine_repository_event(text, integer, bigint, text, text, uuid) TO ld_s03_app;

CREATE FUNCTION intelligence.claim_repository_analysis_job(p_lease_seconds integer, p_max_attempts integer)
RETURNS TABLE (tenant_id uuid, job_id uuid, attempt_id text)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog
AS $$
BEGIN
    IF p_lease_seconds IS NULL OR p_lease_seconds NOT BETWEEN 1 AND 900
        OR p_max_attempts IS NULL OR p_max_attempts NOT BETWEEN 1 AND 20 THEN
        RAISE EXCEPTION 'Invalid worker lease configuration';
    END IF;

    WITH exhausted AS (
        SELECT j.job_id
        FROM intelligence.analysis_jobs j
        WHERE j.event_authority IS NOT NULL
          AND j.status IN ('QUEUED', 'CLAIMED', 'RETRY_PENDING')
          AND j.worker_attempt_count >= p_max_attempts
          AND (j.lease_expires_at <= clock_timestamp()
               OR j.worker_next_attempt_at <= clock_timestamp())
        ORDER BY j.created_at, j.job_id
        FOR UPDATE SKIP LOCKED LIMIT 32
    )
    UPDATE intelligence.analysis_jobs j
       SET status = 'FAILED', result_disposition = 'TERMINAL_FAILED',
           processing_status = 'FAILED', overall_outcome = 'INCONCLUSIVE',
           evidence_status = 'REJECTED', worker_next_attempt_at = NULL,
           safe_diagnostics = '[{"reasonCode":"WORKER_ATTEMPTS_EXHAUSTED"}]'::jsonb,
           updated_at = clock_timestamp(), row_version = row_version + 1
      FROM exhausted e WHERE j.job_id = e.job_id;

    RETURN QUERY
    WITH candidate AS (
        SELECT j.job_id
        FROM intelligence.analysis_jobs j
        WHERE j.event_authority IS NOT NULL
          AND j.worker_attempt_count < p_max_attempts
          AND (
              (j.status IN ('QUEUED', 'RETRY_PENDING') AND j.worker_next_attempt_at <= clock_timestamp())
              OR (j.status IN ('CLAIMED', 'RETRY_PENDING')
                  AND j.worker_next_attempt_at IS NULL AND j.lease_expires_at <= clock_timestamp())
          )
        ORDER BY j.created_at, j.job_id
        FOR UPDATE SKIP LOCKED LIMIT 1
    )
    UPDATE intelligence.analysis_jobs j
       SET status = 'CLAIMED', current_attempt_id = gen_random_uuid()::text,
           lease_expires_at = clock_timestamp() + make_interval(secs => p_lease_seconds),
           worker_attempt_count = j.worker_attempt_count + 1, worker_next_attempt_at = NULL,
           updated_at = clock_timestamp(), row_version = row_version + 1
      FROM candidate c WHERE j.job_id = c.job_id
    RETURNING j.tenant_id, j.job_id, j.current_attempt_id::text;
END;
$$;
REVOKE ALL ON FUNCTION intelligence.claim_repository_analysis_job(integer, integer) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION intelligence.claim_repository_analysis_job(integer, integer) TO ld_s03_app;

CREATE FUNCTION intelligence.guard_repository_analysis_claim()
RETURNS trigger
LANGUAGE plpgsql SET search_path = pg_catalog
AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.event_authority IS NOT NULL AND NEW.status <> 'QUEUED' THEN
            RAISE EXCEPTION 'Repository event job must start queued';
        END IF;
        RETURN NEW;
    END IF;
    IF NEW.event_authority IS DISTINCT FROM OLD.event_authority THEN
        RAISE EXCEPTION 'Repository event authority is immutable';
    END IF;
    IF OLD.event_authority IS NOT NULL THEN
        IF (NEW.tenant_id, NEW.workspace_id, NEW.repository_connection_id, NEW.external_job_key,
            NEW.target_kind, NEW.target_ref, NEW.comparison_intent,
            NEW.comparison_before_sha, NEW.authoritative_target_sha)
            IS DISTINCT FROM
            (OLD.tenant_id, OLD.workspace_id, OLD.repository_connection_id, OLD.external_job_key,
             OLD.target_kind, OLD.target_ref, OLD.comparison_intent,
             OLD.comparison_before_sha, OLD.authoritative_target_sha) THEN
            RAISE EXCEPTION 'Repository event job binding is immutable';
        END IF;
        IF current_user = 'ld_s03_app' AND (
            NEW.current_attempt_id IS DISTINCT FROM OLD.current_attempt_id
            OR NEW.lease_expires_at IS DISTINCT FROM OLD.lease_expires_at
            OR NEW.worker_attempt_count IS DISTINCT FROM OLD.worker_attempt_count
            OR (NEW.status = 'CLAIMED' AND OLD.status <> 'CLAIMED')
        ) THEN
            RAISE EXCEPTION 'Repository event claim requires worker capability';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION intelligence.guard_repository_analysis_claim() FROM PUBLIC;

CREATE TRIGGER guard_repository_analysis_claim
BEFORE INSERT OR UPDATE ON intelligence.analysis_jobs
FOR EACH ROW EXECUTE FUNCTION intelligence.guard_repository_analysis_claim();
