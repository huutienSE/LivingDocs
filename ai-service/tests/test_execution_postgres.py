"""Test FORCE RLS and execution races using the real S05 runtime DB roles."""
import os
import unittest
from concurrent.futures import ThreadPoolExecutor
from uuid import uuid4

import psycopg
from psycopg.errors import InsufficientPrivilege

from app.context_contracts import ContextFailure
from app.context_repository import ContextRepository
from app.execution_repository import ExecutionRepository, fingerprint
from app.workload_auth import Authority
from test_execution_api import execution_payload


@unittest.skipUnless(os.getenv("S05_DISPOSABLE_PG_TEST") == "true", "requires isolated S05 PostgreSQL")
class ExecutionPostgresTest(unittest.TestCase):
    def setUp(self):
        self.options = {"host": "127.0.0.1", "port": os.environ["S05_TEST_PG_PORT"],
                        "dbname": "livingdocs_ai", "sslmode": "disable", "connect_timeout": 3}
        self.app = self.connect("ld_s05_app", "FLOW2_S05_APP_PASSWORD")
        self.worker = self.connect("ld_s05_execution_worker", "FLOW2_S05_EXECUTION_WORKER_PASSWORD")
        self.payload = execution_payload()
        self.scope = self.payload.scope

    def connect(self, role, password_variable):
        connection = ContextRepository({**self.options, "user": role, "password": os.environ[password_variable]})
        self.addCleanup(connection.close)
        connection.verify_runtime_role(role)
        return ExecutionRepository(connection)

    def admit(self, payload=None, key="key-1"):
        payload = payload or self.payload
        return self.app.admit(payload, key, fingerprint(payload), Authority(2, 5), str(uuid4()))

    def test_concurrent_identity_scope_and_cancel_completion(self):
        with ThreadPoolExecutor(max_workers=3) as pool:
            admitted = {row["execution_id"] for row in pool.map(lambda _: self.admit(), range(3))}
        self.assertEqual(admitted, {self.payload.execution_id})
        for payload, key in (
            (self.payload.model_copy(update={"task_kind": "DOCUMENT_UPDATE_SUGGESTION"}), "key-1"),
            (self.payload.model_copy(update={"execution_id": uuid4()}), "different-key"),
            (self.payload, "different-key"),
        ):
            with self.assertRaises(ContextFailure) as error:
                self.admit(payload, key)
            self.assertEqual(error.exception.code, "EXECUTION_IDENTITY_CONFLICT")
        with self.assertRaises(InsufficientPrivilege):
            self.app.claim()
        with self.assertRaises(InsufficientPrivilege), self.worker.database.transaction() as conn:
            conn.execute("SELECT * FROM ai.claim_index_sync()")
        other = self.scope.model_copy(update={"workspace_id": uuid4()})
        for scope in (other, None, other):
            with self.app.database.transaction(scope) as conn:
                self.assertEqual(conn.execute("SELECT count(*) AS n FROM ai.executions").fetchone()["n"], 0)
        self.assertIsNone(self.worker.replay(self.payload.model_copy(update={"scope": other}), "key-1", "0"*64))
        with self.assertRaises(ContextFailure) as denied:
            self.app.get(other, self.payload.execution_id)
        self.assertEqual(denied.exception.status, 404)
        scope, job = self.worker.claim()
        self.assertEqual(scope, self.scope)
        self.assertEqual(job["attempts"], 1)
        self.assertFalse(self.worker.finish(scope, {**job, "attempt_token": uuid4()}, "FAILED", "LATE_RESULT"))
        with ThreadPoolExecutor(max_workers=2) as pool:
            cancel = pool.submit(self.app.cancel, scope, job["execution_id"], "CALLER_CANCELLED")
            finish = pool.submit(self.worker.finish, scope, job, "FAILED", "TEST_FAILURE")
            completed = finish.result()
            if completed:
                with self.assertRaises(ContextFailure):
                    cancel.result()
            else:
                self.assertEqual(cancel.result()["status"], "CANCELLED")
                self.assertEqual(self.app.cancel(scope, job["execution_id"], "SOURCE_SUPERSEDED")["reason_code"],
                                 "CALLER_CANCELLED")
        self.assertFalse(self.worker.finish(scope, job, "FAILED", "LATE_RESULT"))

    def test_lease_recovery_budget_and_deadline(self):
        self.admit()
        scope, job = self.worker.claim()
        old = job
        for attempt in range(2, 5):
            self.expire_lease(job)
            scope, job = self.worker.claim()
            self.assertEqual(job["execution_id"], old["execution_id"])
            self.assertEqual(job["attempts"], attempt)
            self.assertNotEqual(job["attempt_token"], old["attempt_token"])
            self.assertFalse(self.worker.finish(scope, old, "FAILED"))
        self.assertFalse(self.worker.finish(scope, job, "QUEUED", "LLM_UNAVAILABLE"))
        self.expire_lease(job)
        self.assertIsNone(self.worker.claim())
        row = self.app.get(scope, job["execution_id"])
        self.assertEqual((row["status"], row["reason_code"]), ("FAILED", "EXECUTION_RETRY_EXHAUSTED"))

    def test_queue_deadline_is_terminal_even_without_provider_invocation(self):
        self.admit()
        with psycopg.connect(**self.options, user="postgres", password=os.environ["S05_TEST_ADMIN_PASSWORD"]) as admin:
            admin.execute("UPDATE ai.executions SET deadline_at=clock_timestamp()-interval '1 second' "
                          "WHERE execution_id=%s", (self.payload.execution_id,))
        self.assertIsNone(self.worker.claim())
        view = self.app.get(self.scope, self.payload.execution_id)
        self.assertEqual((view["status"], view["attempts"]), ("TIMED_OUT", 0))
        self.assertEqual(view["reason_code"], "EXECUTION_DEADLINE_EXHAUSTED")

    def expire_lease(self, job):
        # Only a disposable DB clock-fixture uses administrative access.
        with psycopg.connect(**self.options, user="postgres", password=os.environ["S05_TEST_ADMIN_PASSWORD"]) as admin:
            admin.execute("UPDATE ai.executions SET lease_until=clock_timestamp()-interval '1 second' WHERE execution_id=%s",
                          (job["execution_id"],))
