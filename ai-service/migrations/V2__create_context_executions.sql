CREATE TABLE ai.executions (
    tenant_id uuid NOT NULL,
    workspace_id uuid NOT NULL,
    repository_id uuid NOT NULL,
    execution_id uuid NOT NULL,
    job_id uuid NOT NULL,
    s03_attempt_id varchar(128) NOT NULL,
    task_kind text NOT NULL CHECK (task_kind IN ('SEMANTIC_ASSESSMENT','DOCUMENT_UPDATE_SUGGESTION')),
    idempotency_key varchar(128) NOT NULL,
    request_fingerprint char(64) NOT NULL,
    request jsonb NOT NULL CHECK (jsonb_typeof(request) = 'object'),
    binding_revision bigint NOT NULL CHECK (binding_revision > 0),
    authz_revision bigint NOT NULL CHECK (authz_revision >= 0),
    correlation_id uuid NOT NULL,
    deadline_at timestamptz NOT NULL,
    status text NOT NULL DEFAULT 'QUEUED' CHECK (status IN (
        'QUEUED','RUNNING','SUCCEEDED','INCONCLUSIVE','BLOCKED','FAILED','TIMED_OUT','CANCELLED','STALE')),
    attempts smallint NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 4),
    next_attempt_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    attempt_token uuid,
    lease_until timestamptz,
    reason_code text,
    result jsonb,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    started_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    finished_at timestamptz,
    PRIMARY KEY (tenant_id, workspace_id, repository_id, execution_id),
    UNIQUE (tenant_id, workspace_id, repository_id, idempotency_key),
    UNIQUE (tenant_id, workspace_id, repository_id, job_id, s03_attempt_id, task_kind),
    CHECK ((status = 'RUNNING') = (attempt_token IS NOT NULL AND lease_until IS NOT NULL)),
    CHECK ((attempt_token IS NULL) = (lease_until IS NULL)),
    CHECK ((status NOT IN ('QUEUED','RUNNING')) = (finished_at IS NOT NULL)),
    CHECK ((status IN ('SUCCEEDED','INCONCLUSIVE')) = (result IS NOT NULL)),
    CHECK (result IS NULL OR jsonb_typeof(result) = 'object')
);

CREATE INDEX execution_pending ON ai.executions (next_attempt_at, lease_until, created_at)
    WHERE status IN ('QUEUED','RUNNING');

ALTER TABLE ai.executions ENABLE ROW LEVEL SECURITY;
ALTER TABLE ai.executions FORCE ROW LEVEL SECURITY;

DO $policies$
DECLARE scope_predicate text := $scope$
    tenant_id = nullif(current_setting('app.tenant_id', true), '')::uuid AND
    workspace_id = nullif(current_setting('app.workspace_id', true), '')::uuid AND
    repository_id = nullif(current_setting('app.repository_id', true), '')::uuid
$scope$;
BEGIN
    EXECUTE format('CREATE POLICY execution_reads ON ai.executions FOR SELECT TO ld_s05_app, ld_s05_execution_worker USING (%s)', scope_predicate);
    EXECUTE format('CREATE POLICY execution_admit ON ai.executions FOR INSERT TO ld_s05_app WITH CHECK ((%s) AND status = ''QUEUED'')', scope_predicate);
    EXECUTE format('CREATE POLICY execution_cancel ON ai.executions FOR UPDATE TO ld_s05_app USING ((%s) AND status IN (''QUEUED'',''RUNNING'')) WITH CHECK ((%s) AND status = ''CANCELLED'')',
        scope_predicate, scope_predicate);
    EXECUTE format('CREATE POLICY execution_complete ON ai.executions FOR UPDATE TO ld_s05_execution_worker USING ((%s) AND status = ''RUNNING'') WITH CHECK ((%s) AND status IN (''QUEUED'',''SUCCEEDED'',''INCONCLUSIVE'',''BLOCKED'',''FAILED'',''TIMED_OUT'',''STALE''))',
        scope_predicate, scope_predicate);
    EXECUTE format('CREATE POLICY execution_context_index ON ai.document_indexes FOR SELECT TO ld_s05_execution_worker USING (%s)', scope_predicate);
    EXECUTE format('CREATE POLICY execution_context_chunks ON ai.context_chunks FOR SELECT TO ld_s05_execution_worker USING (%s)', scope_predicate);
END
$policies$;

GRANT SELECT ON ai.executions TO ld_s05_app, ld_s05_execution_worker;
GRANT INSERT (tenant_id, workspace_id, repository_id, execution_id, job_id, s03_attempt_id,
    task_kind, idempotency_key, request_fingerprint, request, binding_revision, authz_revision,
    correlation_id, deadline_at) ON ai.executions TO ld_s05_app;
GRANT UPDATE (status, attempt_token, lease_until, reason_code, updated_at, finished_at)
    ON ai.executions TO ld_s05_app;
GRANT UPDATE (status, attempt_token, lease_until, reason_code, result, next_attempt_at, updated_at, finished_at)
    ON ai.executions TO ld_s05_execution_worker;
GRANT SELECT ON ai.document_indexes, ai.context_chunks TO ld_s05_execution_worker;

CREATE POLICY execution_queue_read ON ai.executions FOR SELECT TO ld_s05_queue_definer
    USING (status IN ('QUEUED','RUNNING','TIMED_OUT','FAILED'));
CREATE POLICY execution_queue_write ON ai.executions FOR UPDATE TO ld_s05_queue_definer
    USING (status IN ('QUEUED','RUNNING')) WITH CHECK (status IN ('RUNNING','TIMED_OUT','FAILED'));
GRANT SELECT (tenant_id, workspace_id, repository_id, execution_id, status, attempts, next_attempt_at,
    attempt_token, lease_until, deadline_at, created_at, started_at) ON ai.executions TO ld_s05_queue_definer;
GRANT UPDATE (status, attempts, attempt_token, lease_until, reason_code, started_at, updated_at, finished_at)
    ON ai.executions TO ld_s05_queue_definer;

CREATE FUNCTION ai.claim_execution()
RETURNS TABLE (execution_id uuid, tenant_id uuid, workspace_id uuid, repository_id uuid, attempt_token uuid)
LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, pg_temp
AS $claim$
BEGIN
    WITH expired AS (
        SELECT e.tenant_id, e.workspace_id, e.repository_id, e.execution_id
        FROM ai.executions e
        WHERE e.status IN ('QUEUED','RUNNING')
          AND (e.deadline_at <= clock_timestamp() OR (e.attempts >= 4 AND e.lease_until <= clock_timestamp()))
        ORDER BY e.deadline_at, e.execution_id
        LIMIT 25 FOR UPDATE SKIP LOCKED
    )
    UPDATE ai.executions e
    SET status=CASE WHEN e.deadline_at <= clock_timestamp() THEN 'TIMED_OUT' ELSE 'FAILED' END,
        reason_code=CASE WHEN e.deadline_at <= clock_timestamp() THEN 'EXECUTION_DEADLINE_EXHAUSTED' ELSE 'EXECUTION_RETRY_EXHAUSTED' END,
        attempt_token=NULL, lease_until=NULL, finished_at=clock_timestamp(), updated_at=clock_timestamp()
    FROM expired x WHERE (e.tenant_id,e.workspace_id,e.repository_id,e.execution_id)
        = (x.tenant_id,x.workspace_id,x.repository_id,x.execution_id);

    RETURN QUERY
      WITH candidate AS (
        SELECT e.tenant_id, e.workspace_id, e.repository_id, e.execution_id
        FROM ai.executions e WHERE e.deadline_at > clock_timestamp() AND e.attempts < 4
          AND ((e.status='QUEUED' AND e.next_attempt_at <= clock_timestamp())
               OR (e.status='RUNNING' AND e.lease_until <= clock_timestamp()))
        ORDER BY e.next_attempt_at, e.created_at, e.execution_id
        LIMIT 1 FOR UPDATE SKIP LOCKED
      )
      UPDATE ai.executions e
      SET status='RUNNING', attempts=e.attempts+1, attempt_token=gen_random_uuid(), reason_code=NULL,
          lease_until=least(e.deadline_at,clock_timestamp()+interval '240 seconds'),
          started_at=coalesce(e.started_at,clock_timestamp()), updated_at=clock_timestamp()
      FROM candidate x WHERE (e.tenant_id,e.workspace_id,e.repository_id,e.execution_id)
        = (x.tenant_id,x.workspace_id,x.repository_id,x.execution_id)
      RETURNING e.execution_id, e.tenant_id, e.workspace_id, e.repository_id, e.attempt_token;
END
$claim$;

REVOKE ALL ON FUNCTION ai.claim_execution() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION ai.claim_execution() TO ld_s05_execution_worker;
GRANT CREATE ON SCHEMA ai TO ld_s05_queue_definer;
ALTER FUNCTION ai.claim_execution() OWNER TO ld_s05_queue_definer;
REVOKE CREATE ON SCHEMA ai FROM ld_s05_queue_definer;
