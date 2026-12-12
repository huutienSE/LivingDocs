"""PostgreSQL scope, immutable admission and fenced index publication."""
from contextlib import contextmanager
from uuid import uuid4

from psycopg.rows import dict_row
from psycopg.types.json import Jsonb
from psycopg_pool import ConnectionPool

from .context_contracts import ContextFailure, ContextRef, Scope, Snapshot, SyncReceipt, SyncStatus
from .data_gate import CHUNKING_VERSION, POLICY_VERSION

SCOPE = "tenant_id=%s AND workspace_id=%s AND repository_id=%s"


class ContextRepository:
    def __init__(self, db_options):
        self.pool = ConnectionPool(kwargs={**db_options, "row_factory": dict_row}, min_size=0, max_size=5,
                                   timeout=4, open=False)
        self.pool.open()

    def close(self):
        self.pool.close()

    def verify_runtime_role(self, expected):
        with self.transaction() as conn:
            row = conn.execute("""
                SELECT r.rolname, r.rolsuper, r.rolbypassrls,
                    pg_has_role(current_user, n.nspowner, 'MEMBER') AS owns_schema
                FROM pg_roles r CROSS JOIN pg_namespace n
                WHERE r.rolname=current_user AND n.nspname='ai'
                """).fetchone()
            if row is None or row["rolname"] != expected or any(
                    row[key] for key in ("rolsuper", "rolbypassrls", "owns_schema")):
                raise RuntimeError("S05 runtime needs its dedicated unprivileged database role")
    @contextmanager
    def transaction(self, scope=None):
        with self.pool.connection() as conn, conn.transaction():
            conn.execute("SET LOCAL statement_timeout='4500ms'")
            conn.execute("SET LOCAL lock_timeout='2000ms'")
            if scope is not None:
                conn.execute("""
                    SELECT set_config('app.tenant_id', %s, true), set_config('app.workspace_id', %s, true),
                           set_config('app.repository_id', %s, true)
                    """, tuple(map(str, scope.keys())))
            yield conn

    def receipt(self, scope, caller, key, fingerprint):
        with self.transaction(scope) as conn:
            return self._receipt(conn, scope, caller, key, fingerprint)

    def _receipt(self, conn, scope, caller, key, fingerprint):
        row = conn.execute(f"""
            SELECT sync_id,status,document_id,snapshot,request_fingerprint,created_at,updated_at,reason_code
            FROM ai.index_sync_jobs WHERE {SCOPE} AND caller=%s AND idempotency_key=%s
            """, (*scope.keys(), caller, key)).fetchone()
        if row is None:
            return None
        if row["request_fingerprint"] != fingerprint:
            raise ContextFailure(409, "IDEMPOTENCY_KEY_CONFLICT")
        snap = Snapshot.model_validate(row["snapshot"])
        return SyncReceipt(sync_id=row["sync_id"], status=row["status"], document_id=row["document_id"],
                           created_at=row["created_at"], updated_at=row["updated_at"], reason_code=row["reason_code"],
                           document_version_id=snap.document_version_id, content_revision_id=snap.content_revision_id,
                           snapshot_fingerprint=snap.snapshot_fingerprint)

    def admit(self, scope, caller, key, fingerprint, snapshot, authority):
        with self.transaction(scope) as conn:
            inserted = conn.execute("""
                INSERT INTO ai.index_sync_jobs (sync_id,tenant_id,workspace_id,repository_id,document_id,
                    caller,idempotency_key,request_fingerprint,snapshot,binding_revision,authz_revision)
                VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)
                ON CONFLICT (tenant_id,workspace_id,repository_id,caller,idempotency_key) DO NOTHING
                RETURNING generation
                """, (uuid4(), *scope.keys(), snapshot.document_id, caller, key, fingerprint,
                      Jsonb(snapshot.identity()), authority.binding_revision, authority.authz_revision)).fetchone()
            if inserted:
                conn.execute("""
                    INSERT INTO ai.document_indexes (tenant_id,workspace_id,repository_id,document_id,desired_generation)
                    VALUES (%s,%s,%s,%s,%s) ON CONFLICT (tenant_id,workspace_id,repository_id,document_id)
                    DO UPDATE SET desired_generation=greatest(ai.document_indexes.desired_generation,excluded.desired_generation)
                    """, (*scope.keys(), snapshot.document_id, inserted["generation"]))
            return self._receipt(conn, scope, caller, key, fingerprint)

    def claim(self):
        with self.transaction() as conn:
            claim = conn.execute("SELECT * FROM ai.claim_index_sync()").fetchone()
        if claim is None:
            return None
        scope = Scope(tenant_id=claim["tenant_id"], workspace_id=claim["workspace_id"],
                      repository_connection_id=claim["repository_id"])
        with self.transaction(scope) as conn:
            job = conn.execute(f"""
                SELECT sync_id, document_id, snapshot, generation, binding_revision, authz_revision, attempts, attempt_id
                FROM ai.index_sync_jobs WHERE {SCOPE} AND sync_id=%s AND attempt_id=%s
                  AND status='RUNNING' AND lease_until > clock_timestamp()
                """, (*scope.keys(), claim["sync_id"], claim["attempt_id"])).fetchone()
        return (scope, job) if job else None

    @staticmethod
    def still_owns(conn, scope, job):
        return conn.execute(f"""
            SELECT sync_id FROM ai.index_sync_jobs WHERE {SCOPE} AND sync_id=%s AND attempt_id=%s
              AND status='RUNNING' AND lease_until > clock_timestamp() AND expires_at > clock_timestamp()
            FOR UPDATE
            """, (*scope.keys(), job["sync_id"], job["attempt_id"])).fetchone()

    @staticmethod
    def dispose(conn, scope, job, status, reason=None, retry_seconds=0):
        changed = conn.execute(f"""
            UPDATE ai.index_sync_jobs SET status=%s,reason_code=%s,attempt_id=NULL,lease_until=NULL,
                next_attempt_at=clock_timestamp()+make_interval(secs => %s),updated_at=clock_timestamp()
            WHERE {SCOPE} AND sync_id=%s AND attempt_id=%s AND status='RUNNING'
              AND lease_until > clock_timestamp() AND expires_at > clock_timestamp()
            """, (status, reason, retry_seconds, *scope.keys(), job["sync_id"], job["attempt_id"]))
        if changed.rowcount != 1:
            # Rolls back a pointer/chunk swap if the lease expired during the write.
            raise ContextFailure(409, "INDEX_CLAIM_EXPIRED")

    def finish(self, scope, job, status, reason, retry_seconds=0):
        with self.transaction(scope) as conn:
            if self.still_owns(conn, scope, job):
                self.dispose(conn, scope, job, status, reason, retry_seconds)

    def publish(self, scope, job, snapshot, model, chunks, vectors):
        with self.transaction(scope) as conn:
            if not self.still_owns(conn, scope, job):
                return False
            current = conn.execute(f"""
                SELECT desired_generation, active_generation, snapshot_fingerprint, binding_revision,
                    model_version, policy_version, chunking_version
                FROM ai.document_indexes WHERE {SCOPE} AND document_id=%s FOR UPDATE
                """, (*scope.keys(), snapshot.document_id)).fetchone()
            if current is None or current["desired_generation"] != job["generation"]:
                self.dispose(conn, scope, job, SyncStatus.STALE, "NEWER_SYNC_ADMITTED")
                return False
            if (snapshot.indexable and current["active_generation"] is not None
                    and (current["snapshot_fingerprint"], current["binding_revision"], current["model_version"],
                         current["policy_version"], current["chunking_version"])
                    == (snapshot.snapshot_fingerprint, job["binding_revision"], model, POLICY_VERSION, CHUNKING_VERSION)):
                self.dispose(conn, scope, job, SyncStatus.INDEXED)
                return True
            conn.execute(f"DELETE FROM ai.context_chunks WHERE {SCOPE} AND document_id=%s",
                         (*scope.keys(), snapshot.document_id))
            if snapshot.indexable:
                if not chunks or len(chunks) != len(vectors):
                    raise ContextFailure(422, "NO_INDEXABLE_FRAGMENTS")
                with conn.cursor() as cursor:
                    cursor.executemany("""
                        INSERT INTO ai.context_chunks (chunk_id,tenant_id,workspace_id,repository_id,document_id,
                            generation,ordinal,section_path,chunk_text,embedding)
                        VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s::public.vector)
                        """, [(uuid4(), *scope.keys(), snapshot.document_id, job["generation"], ordinal,
                               Jsonb(chunk.section_path), chunk.text, str(vector))
                              for ordinal, (chunk, vector) in enumerate(zip(chunks, vectors, strict=True))])
            conn.execute(f"""
                UPDATE ai.document_indexes SET active_generation=%s,version_id=%s,content_revision_id=%s,
                    content_hash=%s,source_sha=%s,snapshot_fingerprint=%s,binding_revision=%s,
                    model_version=%s,policy_version=%s,chunking_version=%s
                WHERE {SCOPE} AND document_id=%s AND desired_generation=%s
                """, (job["generation"] if snapshot.indexable else None, snapshot.document_version_id,
                      snapshot.content_revision_id, snapshot.content_hash, snapshot.source_sha,
                      snapshot.snapshot_fingerprint, job["binding_revision"], model, POLICY_VERSION, CHUNKING_VERSION,
                      *scope.keys(), snapshot.document_id, job["generation"]))
            self.dispose(conn, scope, job, SyncStatus.INDEXED if snapshot.indexable else SyncStatus.REMOVED,
                         None if snapshot.indexable else snapshot.reason_code)
            return True

    def retrieve(self, scope, snapshots, binding, model, query_vector, top_k):
        # Only locally active chunks whose exact provenance remains in S04's checked snapshot set.
        fingerprints = {str(row.document_id): row.snapshot_fingerprint for row in snapshots if row.indexable}
        if not fingerprints:
            return [], set()
        with self.transaction(scope) as conn:
            # A single MVCC statement obtains coverage and matches from one pointer snapshot.
            rows = conn.execute("""
                WITH active AS MATERIALIZED (
                    SELECT * FROM ai.document_indexes i
                    WHERE i.tenant_id=%s AND i.workspace_id=%s AND i.repository_id=%s
                      AND i.active_generation IS NOT NULL AND i.binding_revision=%s AND i.model_version=%s
                      AND i.policy_version=%s AND i.chunking_version=%s
                      AND i.snapshot_fingerprint=(%s::jsonb ->> i.document_id::text)
                ), hits AS (
                    SELECT c.chunk_id, a.document_id, a.version_id AS document_version_id, a.content_revision_id,
                           a.source_sha,a.content_hash,c.section_path,c.ordinal AS chunk_ordinal,
                           a.model_version AS embedding_model_version,c.chunk_text AS text,
                           c.embedding <=> %s::public.vector AS distance
                    FROM active a JOIN ai.context_chunks c USING (tenant_id,workspace_id,repository_id,document_id)
                    WHERE c.generation = a.active_generation
                    ORDER BY distance,c.chunk_id LIMIT %s
                )
                SELECT ARRAY(SELECT document_id FROM active) AS indexed,
                    coalesce((SELECT jsonb_agg(to_jsonb(hits) ORDER BY distance,chunk_id) FROM hits),'[]'::jsonb) AS hits
                """, (*scope.keys(), binding, model, POLICY_VERSION, CHUNKING_VERSION, Jsonb(fingerprints),
                      str(query_vector), top_k)).fetchone()
        return [ContextRef.model_validate(row) for row in rows["hits"]], set(rows["indexed"])
