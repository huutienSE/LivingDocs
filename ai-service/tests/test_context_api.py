import unittest
from unittest.mock import Mock
from uuid import uuid4

from fastapi.testclient import TestClient

from app.context_contracts import ContextFailure, IndexSyncRequest, Scope, ScopedRetrievalRequest
from app.context_service import ContextService
from app.main import app
from app.workload_auth import Authority, INDEX_SYNC, RETRIEVAL
from test_data_gate import snapshot


class ContextContractTest(unittest.TestCase):
    def setUp(self):
        self.scope = Scope(tenant_id=uuid4(), workspace_id=uuid4(), repository_connection_id=uuid4())
        self.v1 = snapshot("Original content")
        self.key = uuid4()
        self.stamp = Authority(2, 3)
        self.repo, self.clients, self.auth = Mock(), Mock(), Mock()
        self.auth.current.return_value = ("test-token", self.stamp)
        self.service = ContextService(self.repo, self.clients, self.auth)
        self.body = IndexSyncRequest(scope=self.scope, document_id=self.v1.document_id)

    def test_replay_does_not_resolve_v2_but_rechecks_current_authority(self):
        self.repo.receipt.side_effect = [None, "receipt-v1"]
        self.repo.admit.return_value = "receipt-v1"
        self.clients.snapshots.return_value = [self.v1]
        self.assertEqual(self.service.sync(self.body, self.key, self.stamp), "receipt-v1")
        self.clients.snapshots.return_value = [self.v1.model_copy(update={"document_version_id": uuid4()})]
        self.assertEqual(self.service.sync(self.body, self.key, self.stamp), "receipt-v1")
        self.assertEqual(self.clients.snapshots.call_count, 1)
        self.assertEqual(self.repo.admit.call_count, 1)
        self.auth.current.return_value = ("test-token", Authority(2, 4))
        with self.assertRaises(ContextFailure):
            self.service.sync(self.body, self.key, self.stamp)
        self.assertEqual(self.repo.receipt.call_count, 2)

    def test_fingerprint_uses_original_payload(self):
        self.repo.receipt.return_value = None
        self.clients.snapshots.return_value = [self.v1]
        self.service.sync(self.body, self.key, self.stamp)
        first = self.repo.admit.call_args.args[3]
        self.clients.snapshots.return_value = [self.v1.model_copy(update={"document_version_id": uuid4()})]
        self.service.sync(self.body, self.key, self.stamp)
        self.assertEqual(first, self.repo.admit.call_args.args[3])
        self.assertNotEqual(self.repo.admit.call_args_list[0].args[4], self.repo.admit.call_args_list[1].args[4])

    def test_retrieval_rejects_version_changed_during_query(self):
        query = ScopedRetrievalRequest(scope=self.scope, query_text="Retry",
            targets=[{"documentId":self.v1.document_id, "documentVersionId":self.v1.document_version_id}])
        self.clients.snapshots.side_effect = [[self.v1], [self.v1.model_copy(update={"version_revision": 7})]]
        self.clients.embed.return_value = [[1.0]]
        self.repo.retrieve.return_value = ([], set())
        with self.assertRaises(ContextFailure) as rejected:
            self.service.retrieve(query, self.stamp)
        self.assertEqual(rejected.exception.code, "PUBLISHED_SNAPSHOT_CHANGED")

    def test_runtime_contract_and_safe_invalid_requests(self):
        with TestClient(app) as http:
            spec = http.get("/openapi.json").json()
            self.assertEqual(spec["paths"][INDEX_SYNC]["post"]["operationId"], "api169_post")
            self.assertEqual(spec["paths"][RETRIEVAL]["post"]["operationId"], "api168_post")
            response = http.post(RETRIEVAL, json={"queryText": "password: avoid-echoing-value"})
            self.assertEqual(response.status_code, 400)
            self.assertNotIn("avoid-echoing-value", response.text)
            self.assertEqual(http.post(RETRIEVAL, content=b"a"*17000).status_code, 413)
