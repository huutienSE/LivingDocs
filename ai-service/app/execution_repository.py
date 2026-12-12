"""Scoped execution rows and lease-fenced transitions."""
import hashlib
import json
from uuid import UUID

from psycopg.types.json import Jsonb

from .context_contracts import ContextFailure, Scope
from .context_repository import SCOPE
from .execution_contracts import ExecutionView


def fingerprint(payload):
    canonical = json.dumps(payload.model_dump(mode="json", by_alias=True), sort_keys=True,
                           separators=(",", ":"), ensure_ascii=False)
    return hashlib.sha256(canonical.encode()).hexdigest()


def execution_view(row):
    return ExecutionView(
        execution_id=row["execution_id"], job_id=row["job_id"], attempt_id=row["s03_attempt_id"],
        task_kind=row["task_kind"], status=row["status"], attempts=row["attempts"],
        deadline_at=row["deadline_at"], created_at=row["created_at"], started_at=row["started_at"],
        updated_at=row["updated_at"], finished_at=row["finished_at"], reason_code=row["reason_code"],
        correlation_id=row["correlation_id"],
    )


class ExecutionRepository:
    def __init__(self, database):
        self.database = database

    @staticmethod
    def existing(conn, payload, key, digest):
        rows = conn.execute(f"""
            SELECT * FROM ai.executions WHERE {SCOPE} AND
              (execution_id=%s OR idempotency_key=%s OR (job_id,s03_attempt_id,task_kind)=(%s,%s,%s))
            """, (*payload.scope.keys(), payload.execution_id, key, payload.job_id,
                  payload.attempt_id, payload.task_kind)).fetchall()
        if not rows:
            return None
        if len(rows) != 1 or (rows[0]["execution_id"], rows[0]["idempotency_key"], rows[0]["request_fingerprint"]) != (
                payload.execution_id, key, digest):
            raise ContextFailure(409, "EXECUTION_IDENTITY_CONFLICT")
        return rows[0]

    def replay(self, payload, key, digest):
        with self.database.transaction(payload.scope) as conn:
            return self.existing(conn, payload, key, digest)

    def admit(self, payload, key, digest, authority, correlation_id):
        with self.database.transaction(payload.scope) as conn:
            row = conn.execute("""
                INSERT INTO ai.executions (tenant_id,workspace_id,repository_id,execution_id,job_id,s03_attempt_id,
                    task_kind,idempotency_key,request_fingerprint,request,binding_revision,authz_revision,
                    correlation_id,deadline_at)
                SELECT %s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s WHERE %s > clock_timestamp()
                ON CONFLICT DO NOTHING RETURNING *
                """, (*payload.scope.keys(), payload.execution_id, payload.job_id, payload.attempt_id,
                      payload.task_kind, key, digest, Jsonb(payload.model_dump(mode="json", by_alias=True)),
                      authority.binding_revision, authority.authz_revision, UUID(correlation_id),
                      payload.deadline_at, payload.deadline_at)).fetchone()
            if row is None:
                row = self.existing(conn, payload, key, digest)
            if row is None:
                raise ContextFailure(422, "INVALID_EXECUTION_DEADLINE")
            return row

    @staticmethod
    def find(conn, scope, execution_id):
        row = conn.execute(f"SELECT * FROM ai.executions WHERE {SCOPE} AND execution_id=%s",
                           (*scope.keys(), execution_id)).fetchone()
        if row is None:
            raise ContextFailure(404, "EXECUTION_NOT_FOUND")
        return row

    def get(self, scope, execution_id):
        with self.database.transaction(scope) as conn:
            return self.find(conn, scope, execution_id)

    def cancel(self, scope, execution_id, reason):
        with self.database.transaction(scope) as conn:
            row = conn.execute(f"""
                UPDATE ai.executions SET status='CANCELLED',reason_code=%s,attempt_token=NULL,lease_until=NULL,
                  updated_at=clock_timestamp(),finished_at=clock_timestamp()
                WHERE {SCOPE} AND execution_id=%s AND status IN ('QUEUED','RUNNING')
                    AND deadline_at>clock_timestamp()
                RETURNING *
                """, (reason, *scope.keys(), execution_id)).fetchone()
            if row is not None:
                return row
            row = self.find(conn, scope, execution_id)
            if row["status"] in ("QUEUED", "RUNNING", "TIMED_OUT"):
                raise ContextFailure(409, "EXECUTION_DEADLINE_EXHAUSTED")
            if row["status"] != "CANCELLED":
                raise ContextFailure(409, "EXECUTION_ALREADY_TERMINAL")
            return row

    def claim(self):
        with self.database.transaction() as conn:
            claim = conn.execute("SELECT * FROM ai.claim_execution()").fetchone()
        if claim is None:
            return None
        scope = Scope(tenant_id=claim["tenant_id"], workspace_id=claim["workspace_id"],
                      repository_connection_id=claim["repository_id"])
        job = self.get(scope, claim["execution_id"])
        if job["attempt_token"] == claim["attempt_token"] and job["status"] == "RUNNING":
            return scope, job
        return None

    def owns(self, scope, job):
        with self.database.transaction(scope) as conn:
            row = conn.execute(f"""
                SELECT 1 FROM ai.executions WHERE {SCOPE} AND execution_id=%s AND attempt_token=%s
                   AND status='RUNNING' AND lease_until>clock_timestamp() AND deadline_at>clock_timestamp()
                """, (*scope.keys(), job["execution_id"], job["attempt_token"])).fetchone()
            return row is not None

    def finish(self, scope, job, status, reason=None, result=None, retry_delay=0):
        with self.database.transaction(scope) as conn:
            return conn.execute(f"""
                UPDATE ai.executions SET status=%s,reason_code=%s,result=%s,attempt_token=NULL,lease_until=NULL,
                    updated_at=clock_timestamp(),
                    next_attempt_at=clock_timestamp()+make_interval(secs=>%s),
                    finished_at=CASE WHEN %s='QUEUED' THEN NULL ELSE clock_timestamp() END
                WHERE {SCOPE} AND execution_id=%s AND attempt_token=%s AND status='RUNNING'
                    AND lease_until>clock_timestamp() AND deadline_at>clock_timestamp()
                    AND (%s<>'QUEUED' OR (attempts<4 AND clock_timestamp()+make_interval(secs=>%s)<deadline_at))
                """, (status, reason, None if result is None else Jsonb(result.model_dump(mode="json", by_alias=True)),
                      retry_delay, status, *scope.keys(), job["execution_id"], job["attempt_token"],
                      status, retry_delay)).rowcount == 1
