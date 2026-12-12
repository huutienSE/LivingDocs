-- Provisioning installs vector and pre-creates the least-privilege S05 roles.
CREATE TABLE ai.document_indexes (
    tenant_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    repository_id uuid NOT NULL,
    document_id uuid NOT NULL,
    desired_generation bigint NOT NULL,
    active_generation bigint,
    version_id uuid,
    content_revision_id uuid,
    content_hash text,
    source_sha text,
    snapshot_fingerprint text,
    binding_revision bigint,
    model_version text,
    policy_version text,
    chunking_version text,
    PRIMARY KEY (tenant_id, workspace_id, repository_id, document_id),
    CHECK (active_generation IS NULL OR active_generation <= desired_generation)
);

CREATE TABLE ai.index_sync_jobs (
    sync_id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    repository_id uuid NOT NULL,
    document_id uuid NOT NULL,
    caller text NOT NULL CHECK (caller = 'workload:s03'),
    idempotency_key uuid NOT NULL,
    request_fingerprint char(64) NOT NULL,
    generation bigint GENERATED ALWAYS AS IDENTITY,
    snapshot jsonb NOT NULL CHECK (jsonb_typeof(snapshot) = 'object' AND NOT snapshot ? 'text'),
    binding_revision bigint NOT NULL CHECK (binding_revision > 0),
    authz_revision bigint NOT NULL CHECK (authz_revision >= 0),
    status text NOT NULL DEFAULT 'QUEUED' CHECK (
        status IN ('QUEUED','RUNNING','INDEXED','REMOVED','STALE','BLOCKED','FAILED')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 4),
    next_attempt_at timestamptz NOT NULL DEFAULT now(),
    attempt_id uuid,
    lease_until timestamptz,
    expires_at timestamptz NOT NULL DEFAULT now() + interval '20 minutes',
    reason_code text,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant_id, workspace_id, repository_id, caller, idempotency_key),
    CHECK ((status = 'RUNNING') = (attempt_id IS NOT NULL AND lease_until IS NOT NULL))
);

CREATE INDEX index_sync_pending ON ai.index_sync_jobs (next_attempt_at, lease_until, created_at)
    WHERE status IN ('QUEUED', 'RUNNING');

CREATE TABLE ai.context_chunks (
    chunk_id uuid PRIMARY KEY,
    tenant_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    repository_id uuid NOT NULL,
    document_id uuid NOT NULL,
    generation bigint NOT NULL,
    ordinal integer NOT NULL CHECK (ordinal >= 0),
    section_path jsonb NOT NULL CHECK (jsonb_typeof(section_path) = 'array'),
    chunk_text text NOT NULL CHECK (octet_length(chunk_text) BETWEEN 1 AND 2048),
    embedding public.vector(1024) NOT NULL,
    UNIQUE (tenant_id, workspace_id, repository_id, document_id, generation, ordinal),
    FOREIGN KEY (tenant_id, workspace_id, repository_id, document_id)
        REFERENCES ai.document_indexes (tenant_id, workspace_id, repository_id, document_id)
);

DO $ddl$
DECLARE target text;
BEGIN
  FOREACH target IN ARRAY ARRAY['index_sync_jobs','document_indexes','context_chunks'] LOOP
    EXECUTE format('ALTER TABLE ai.%I ENABLE ROW LEVEL SECURITY', target);
    EXECUTE format('ALTER TABLE ai.%I FORCE ROW LEVEL SECURITY', target);
    EXECUTE format($policy$
      CREATE POLICY runtime_scopes ON ai.%I TO ld_s05_app, ld_s05_index_worker
        USING (
          tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid
          AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
          AND repository_id = nullif(current_setting('app.repository_id', true), '')::uuid
        ) WITH CHECK (
          tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid
          AND workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid
          AND repository_id = nullif(current_setting('app.repository_id', true), '')::uuid
        )
    $policy$, target);
  END LOOP;
END
$ddl$;

GRANT SELECT, INSERT ON ai.index_sync_jobs TO ld_s05_app;
GRANT SELECT, INSERT, UPDATE (desired_generation) ON ai.document_indexes TO ld_s05_app;
GRANT SELECT ON ai.context_chunks TO ld_s05_app;
GRANT SELECT ON ai.index_sync_jobs TO ld_s05_index_worker;
GRANT UPDATE (status, attempt_id, lease_until, next_attempt_at, reason_code, updated_at)
    ON ai.index_sync_jobs TO ld_s05_index_worker;
GRANT SELECT ON ai.document_indexes TO ld_s05_index_worker;
GRANT UPDATE (active_generation, version_id, content_revision_id, content_hash, source_sha,
    snapshot_fingerprint, binding_revision, model_version, policy_version, chunking_version)
    ON ai.document_indexes TO ld_s05_index_worker;
GRANT SELECT, INSERT, DELETE ON ai.context_chunks TO ld_s05_index_worker;

-- Only this NOLOGIN role can see the scheduling columns across scopes. It has no
-- SELECT on the snapshot, idempotency key, or chunk/vector data.
CREATE POLICY claim_queue_select ON ai.index_sync_jobs FOR SELECT TO ld_s05_queue_definer USING (true);
CREATE POLICY claim_queue_update ON ai.index_sync_jobs FOR UPDATE TO ld_s05_queue_definer
    USING (status IN ('QUEUED','RUNNING')) WITH CHECK (status IN ('RUNNING','FAILED'));
GRANT SELECT (sync_id, tenant_id, workspace_id, repository_id, status, attempts,
    next_attempt_at, lease_until, attempt_id, expires_at, created_at)
    ON ai.index_sync_jobs TO ld_s05_queue_definer;
GRANT UPDATE (status, attempts, attempt_id, lease_until, reason_code, updated_at)
    ON ai.index_sync_jobs TO ld_s05_queue_definer;

CREATE FUNCTION ai.claim_index_sync()
RETURNS TABLE (sync_id uuid, tenant_id uuid, workspace_id uuid, repository_id uuid, attempt_id uuid)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $claim$
BEGIN
    WITH expired AS (
        SELECT jobs.sync_id FROM ai.index_sync_jobs jobs
        WHERE jobs.status IN ('QUEUED','RUNNING')
          AND (jobs.expires_at <= clock_timestamp()
               OR (jobs.attempts >= 4 AND jobs.lease_until <= clock_timestamp()))
        ORDER BY jobs.expires_at, jobs.sync_id LIMIT 25 FOR UPDATE SKIP LOCKED
    )
    UPDATE ai.index_sync_jobs jobs SET status='FAILED', attempt_id=NULL, lease_until=NULL,
        reason_code='INDEX_SYNC_DEADLINE_EXHAUSTED', updated_at=clock_timestamp()
    FROM expired WHERE jobs.sync_id=expired.sync_id;
    RETURN QUERY
      WITH candidate AS (
        SELECT jobs.sync_id FROM ai.index_sync_jobs jobs
        WHERE jobs.expires_at > clock_timestamp() AND jobs.attempts < 4
          AND ((jobs.status='QUEUED' AND jobs.next_attempt_at <= clock_timestamp())
                OR (jobs.status='RUNNING' AND jobs.lease_until <= clock_timestamp()))
        ORDER BY jobs.next_attempt_at, jobs.created_at, jobs.sync_id
        LIMIT 1 FOR UPDATE SKIP LOCKED
      )
      UPDATE ai.index_sync_jobs jobs SET status='RUNNING',
          attempts=jobs.attempts+1, attempt_id=gen_random_uuid(),
          lease_until=least(jobs.expires_at, clock_timestamp()+interval '10 minutes'),
          updated_at=clock_timestamp()
      FROM candidate WHERE jobs.sync_id=candidate.sync_id
      RETURNING jobs.sync_id, jobs.tenant_id, jobs.workspace_id, jobs.repository_id, jobs.attempt_id;
END
$claim$;

REVOKE ALL ON FUNCTION ai.claim_index_sync() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ai.claim_index_sync() TO ld_s05_index_worker;
GRANT CREATE ON SCHEMA ai TO ld_s05_queue_definer;
ALTER FUNCTION ai.claim_index_sync() OWNER TO ld_s05_queue_definer;
REVOKE CREATE ON SCHEMA ai FROM ld_s05_queue_definer;
