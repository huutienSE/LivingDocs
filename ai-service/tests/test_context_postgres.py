"""Integration tests. Requires a disposable PostgreSQL database with S05 roles and Flyway V1."""
import os
import unittest
from concurrent.futures import ThreadPoolExecutor
from uuid import uuid4

from psycopg.errors import InsufficientPrivilege

from app.context_contracts import ContextFailure, Scope, SyncStatus
from app.context_repository import ContextRepository
from app.data_gate import content_chunks
from app.workload_auth import Authority
from test_data_gate import snapshot


@unittest.skipUnless(os.getenv("S05_DISPOSABLE_PG_TEST") == "true", "requires isolated S05 PostgreSQL")
class ContextPostgresIntegrationTest(unittest.TestCase):
    def setUp(self):
        options = {"host": "127.0.0.1", "port": os.environ["S05_TEST_PG_PORT"],
                   "dbname": "livingdocs_ai", "sslmode": "disable", "connect_timeout": 3}
        self.app = ContextRepository({
            **options, "user": "ld_s05_app", "password": os.environ["FLOW2_S05_APP_PASSWORD"],
        })
        self.worker = ContextRepository({
            **options, "user": "ld_s05_index_worker", "password": os.environ["FLOW2_S05_INDEX_WORKER_PASSWORD"],
        })
        self.addCleanup(self.worker.close)
        self.addCleanup(self.app.close)
        self.scope = Scope(tenant_id=uuid4(), workspace_id=uuid4(), repository_connection_id=uuid4())
        self.state = snapshot("# Retry\nUse five attempts.")
        self.authority = Authority(2, 3)
        self.vector = [1.0] + [0.0] * 1023

    def admit(self, key, state=None, fingerprint="a" * 64):
        return self.app.admit(self.scope, "workload:s03", key, fingerprint, state or self.state, self.authority)

    def test_concurrent_same_key_currentness_lease_and_pool_scope(self):
        key = uuid4()
        with ThreadPoolExecutor(max_workers=3) as pool:
            ids = {item.sync_id for item in pool.map(lambda _: self.admit(key), range(3))}
        self.assertEqual(len(ids), 1)
        with self.assertRaises(ContextFailure) as wrong_payload:
            self.admit(key, fingerprint="b" * 64)
        self.assertEqual(wrong_payload.exception.code, "IDEMPOTENCY_KEY_CONFLICT")

        with self.assertRaises(InsufficientPrivilege):
            self.app.claim()
        _, first = self.worker.claim()
        self.assertEqual(first["sync_id"], next(iter(ids)))

        later = self.state.model_copy(update={"version_no": 2, "version_revision": 7,
                "document_version_id": uuid4(), "content_revision_id": uuid4(), "snapshot_fingerprint": "c"*64})
        second = self.admit(uuid4(), later)
        with self.worker.transaction(self.scope) as conn:
            # Simulated expiry on the disposable DB, using the real worker role.
            conn.execute("UPDATE ai.index_sync_jobs SET lease_until=clock_timestamp()-interval '1 second' "
                         "WHERE sync_id=%s", (first["sync_id"],))
        _, recovered = self.worker.claim()
        self.assertEqual(recovered["sync_id"], first["sync_id"])
        self.assertNotEqual(recovered["attempt_id"], first["attempt_id"])
        self.assertFalse(self.worker.publish(self.scope, first, self.state, "model", [], []))
        self.assertFalse(self.worker.publish(self.scope, recovered, self.state, "model", [], []))
        _, active = self.worker.claim()
        self.assertEqual(active["sync_id"], second.sync_id)

        chunks = content_chunks(later)
        self.assertTrue(self.worker.publish(self.scope, active, later, "model", chunks, [self.vector] * len(chunks)))
        hits, indexed = self.app.retrieve(self.scope, [later], 2, "model", self.vector, 5)
        self.assertEqual(indexed, {self.state.document_id})
        self.assertTrue(hits)
        self.assertEqual({hit.document_version_id for hit in hits}, {later.document_version_id})
        self.assertEqual(self.app.retrieve(self.scope, [self.state], 2, "model", self.vector, 5), ([], set()))
        prior = self.app.receipt(self.scope, "workload:s03", key, "a" * 64)
        self.assertEqual(prior.status, SyncStatus.STALE)
        self.assertEqual(prior.document_version_id, self.state.document_version_id)

        other = self.scope.model_copy(update={"workspace_id": uuid4()})
        for scope in (other, None, other):
            with self.app.transaction(scope) as conn:
                self.assertEqual(conn.execute("SELECT current_user AS role").fetchone()["role"], "ld_s05_app")
                self.assertEqual(conn.execute(
                    "SELECT count(*) AS count FROM ai.index_sync_jobs").fetchone()["count"], 0)
