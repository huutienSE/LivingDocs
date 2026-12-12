CREATE TABLE intelligence.controlled_draft_work (
    tenant_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    repository_connection_id uuid NOT NULL,
    job_id uuid NOT NULL,
    attempt_id varchar(128) NOT NULL,
    execution_id uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    operation_id uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    seed jsonb NOT NULL,
    deadline_at timestamptz NOT NULL,
    next_poll_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    lease uuid,
    lease_until timestamptz,
    polls integer NOT NULL DEFAULT 0 CHECK (polls >= 0),
    state varchar(30) NOT NULL CHECK (state IN ('PREPARING', 'INDEXING', 'EXECUTING', 'MATERIALIZING',
        'PREVIEW', 'DRAFT_CREATED', 'INCONCLUSIVE', 'BLOCKED', 'STALE', 'TIMED_OUT')),
    reason varchar(100),
    execution_request jsonb,
    execution_fingerprint varchar(64),
    candidate_request jsonb,
    candidate_fingerprint varchar(64),
    draft_version_id uuid,
    confidence_band varchar(18),
    needs_attention boolean NOT NULL DEFAULT false,
    result_provenance jsonb,
    PRIMARY KEY (tenant_id, job_id),
    FOREIGN KEY (tenant_id, job_id) REFERENCES intelligence.analysis_jobs (tenant_id, job_id),
    CHECK ((lease IS NULL) = (lease_until IS NULL)),
    CHECK ((execution_request IS NULL) = (execution_fingerprint IS NULL)),
    CHECK ((candidate_request IS NULL) = (candidate_fingerprint IS NULL)),
    CHECK ((state = 'DRAFT_CREATED') = (draft_version_id IS NOT NULL))
);
ALTER TABLE intelligence.controlled_draft_work ENABLE ROW LEVEL SECURITY;
ALTER TABLE intelligence.controlled_draft_work FORCE ROW LEVEL SECURITY;

CREATE POLICY controlled_draft_work_app ON intelligence.controlled_draft_work
    TO ld_s03_app USING (
        tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid
        AND workspace_id = nullif(current_setting('app.ai_workspace_id', true), '')::uuid
        AND repository_connection_id = nullif(current_setting('app.ai_repository_id', true), '')::uuid);
CREATE POLICY controlled_draft_work_claim ON intelligence.controlled_draft_work
    TO ld_s03_migrator USING (true) WITH CHECK (true);
REVOKE ALL ON intelligence.controlled_draft_work FROM PUBLIC;
GRANT SELECT, INSERT, UPDATE ON intelligence.controlled_draft_work TO ld_s03_app;
CREATE INDEX controlled_draft_work_ready ON intelligence.controlled_draft_work (next_poll_at, tenant_id, job_id)
    WHERE state IN ('PREPARING', 'INDEXING', 'EXECUTING', 'MATERIALIZING');

CREATE FUNCTION intelligence.claim_controlled_draft_work()
RETURNS TABLE (tenant uuid, workspace uuid, repository uuid, job uuid, claim_token uuid)
LANGUAGE sql SECURITY DEFINER SET search_path = pg_catalog
AS $$
    WITH ready AS (
        SELECT work.tenant_id, work.job_id
          FROM intelligence.controlled_draft_work work
         WHERE work.state IN ('PREPARING', 'INDEXING', 'EXECUTING', 'MATERIALIZING')
           AND work.next_poll_at <= clock_timestamp()
           AND (work.lease_until IS NULL OR work.lease_until <= clock_timestamp())
         ORDER BY work.next_poll_at, work.tenant_id, work.job_id
         LIMIT 1 FOR UPDATE SKIP LOCKED
    )
    UPDATE intelligence.controlled_draft_work work
       SET lease = gen_random_uuid(), lease_until = clock_timestamp() + interval '80 seconds', polls = work.polls + 1
      FROM ready
     WHERE (work.tenant_id, work.job_id) = (ready.tenant_id, ready.job_id)
    RETURNING work.tenant_id, work.workspace_id, work.repository_connection_id, work.job_id, work.lease;
$$;
REVOKE ALL ON FUNCTION intelligence.claim_controlled_draft_work() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION intelligence.claim_controlled_draft_work() TO ld_s03_app;
