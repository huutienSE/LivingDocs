"""Contract, grounding and fail-closed checks without calling a model."""
import unittest
from datetime import datetime, timedelta, timezone
from types import SimpleNamespace
from unittest.mock import Mock
from uuid import uuid4

import httpx
import jwt
from cryptography.hazmat.primitives.asymmetric import rsa
from fastapi.testclient import TestClient

from app.context_contracts import ContextFailure, ContextRef
from app.data_gate import execution_evidence
from app.execution_contracts import ExecutionRequest, ModelAssessment, PublishedStamp
from app.execution_service import ExecutionService, confidence, ground, normalize_similarity
from app.llm_client import MODEL, OllamaExecutionClient, provider_timing
from app.main import app
from app.workload_auth import Authority, WorkloadAuth


def execution_payload(*, deadline_seconds=90):
    head, base = "a" * 40, "b" * 40
    return ExecutionRequest.model_validate({
        "scope": {"tenantId": uuid4(), "workspaceId": uuid4(), "repositoryConnectionId": uuid4()},
        "executionId": uuid4(), "jobId": uuid4(), "attemptId": str(uuid4()), "taskKind": "SEMANTIC_ASSESSMENT",
        "providerAttemptBudget": 4,
        "deadlineAt": datetime.now(timezone.utc) + timedelta(seconds=deadline_seconds),
        "sourceBinding": {"targetKind": "TRACKED_BRANCH", "targetRef": "refs/heads/main",
                          "headSha": head, "comparisonSha": base, "configRevision": "v1:1:1",
                          "targetGeneration": 1, "bindingRevision": 1, "policyRevision": 1},
        "candidates": [{"candidateId": "c1", "sectionPath": ["Statuses"], "bindingId": "binding1",
                        "claimId": "claim1", "documentId": uuid4(), "documentVersionId": uuid4(),
                        "documentBoundSha": base, "sourceFacts": [
                            {"evidenceId": "evidence-1", "path": "src/Status.java", "symbol": "Status#get",
                             "facet": "API_ROUTE", "before": {"sha": base, "value": "/previous"},
                             "after": {"sha": head, "value": "/current"}}]}],
    })


def context(payload, text="The path is /previous.", distance=0.15):
    candidate = payload.candidates[0]
    hit = ContextRef(
        chunk_id=uuid4(), document_id=candidate.document_id, document_version_id=candidate.document_version_id,
        content_revision_id=uuid4(), source_sha=candidate.document_bound_sha, content_hash="c"*64,
        section_path=candidate.section_path, chunk_ordinal=0, embedding_model_version="bge-m3:test",
        text=text, distance=distance,
    )
    published = PublishedStamp(document_id=hit.document_id, document_version_id=hit.document_version_id,
                               content_revision_id=hit.content_revision_id, snapshot_fingerprint="d"*64,
                               source_sha=hit.source_sha)
    return candidate, hit, published


def prediction(verdict="BEHAVIOR_MISMATCH", quote="/previous", value="/current", context_ref=1):
    return ModelAssessment.model_validate({
        "candidateRef": 1, "verdict": verdict, "rationale": "The route changed.",
        "claims": [{"factRef": 1, "contextRef": context_ref,
                    "documentQuote": quote, "observedValue": value}],
        "modelConfidence": 0.9,
    })


class ExecutionBoundaryTest(unittest.TestCase):
    def test_contract_and_disabled_routes(self):
        with TestClient(app) as client:
            schema = client.get("/openapi.json").json()
            for path, method, number in (
                ("", "post", 164), ("/{executionId}", "get", 165),
                ("/{executionId}/result", "get", 166), ("/{executionId}/cancel", "post", 167),
            ):
                operation = schema["paths"]["/internal/v1/ai/executions" + path][method]
                self.assertEqual(operation["operationId"], f"api{number}_{method}")
                self.assertEqual(operation["security"], [{"serviceAuth": []}])
            response = client.get("/internal/v1/ai/executions/" + str(uuid4()))
            self.assertEqual((response.status_code, response.json()["code"]), (503, "EXECUTION_SERVICE_DISABLED"))
            invalid = client.post("/internal/v1/ai/executions", json={"password": "never-echo"})
            self.assertEqual(invalid.status_code, 400)
            self.assertNotIn("never-echo", invalid.text)

    def test_grounded_mismatch_and_consistency_receive_versioned_confidence(self):
        payload = execution_payload()
        candidate, hit, published = context(payload)
        mismatch = ground(candidate, [hit], published, prediction())
        self.assertEqual(mismatch.verdict, "BEHAVIOR_MISMATCH")
        self.assertEqual(mismatch.grounded_claims[0].evidence_id, "evidence-1")
        self.assertEqual(mismatch.confidence.band, "HIGH")
        self.assertEqual(mismatch.confidence.score, 0.94)
        self.assertEqual(mismatch.confidence.policy_version, "ld-dec-020-v1")
        current = hit.model_copy(update={"text": "The path is /current."})
        consistent = ground(candidate, [current], published, prediction("BEHAVIOR_CONSISTENT", "/current"))
        self.assertEqual(consistent.verdict, "BEHAVIOR_CONSISTENT")

    def test_existing_citation_does_not_validate_contradiction_or_unrelated_context(self):
        candidate, hit, published = context(execution_payload())
        for output, source in (
            (prediction(value="/invented"), hit),
            (prediction("BEHAVIOR_CONSISTENT"), hit),
            (prediction(), hit.model_copy(update={"text": "An unrelated operational procedure."})),
        ):
            result = ground(candidate, [source], published, output)
            self.assertEqual(result.verdict, "INCONCLUSIVE")
            self.assertEqual(result.reason_code, "CLAIM_NOT_SUPPORTED")
            self.assertIsNone(result.confidence.score)
        with self.assertRaises(ContextFailure) as error:
            ground(candidate, [hit], published, prediction(context_ref=2))
        self.assertEqual(error.exception.code, "INVALID_MODEL_CITATION")
        output = prediction().model_copy(update={"claims": []})
        self.assertEqual(ground(candidate, [hit], published, output).reason_code, "MANDATORY_EVIDENCE_MISSING")

    def test_data_gate_blocks_sensitive_paths_and_secrets_before_admission(self):
        payload = execution_payload()
        fact = payload.candidates[0].source_facts[0]
        evidence = fact.model_copy(update={"path": "src/.env"})
        payload.candidates[0].source_facts[0] = evidence
        with self.assertRaises(ContextFailure):
            execution_evidence(payload)
        payload.candidates[0].source_facts[0] = fact
        fact.after.value = "password=never-ship"
        repo = Mock()
        repo.replay.return_value = None
        auth = Mock()
        auth.current.return_value = ("safe-test-token", Authority(1, 1))
        service = ExecutionService(repo, Mock(), auth, 300)
        with self.assertRaises(ContextFailure) as blocked:
            service.admit(payload, "key", Authority(1, 1), str(uuid4()))
        self.assertEqual(blocked.exception.code, "AI_POLICY_BLOCKED")
        repo.admit.assert_not_called()

    def test_section_replacement_only_accepts_verifiable_edits(self):
        payload = execution_payload()
        payload.task_kind = "DOCUMENT_UPDATE_SUGGESTION"
        candidate, hit, published = context(payload, "# Statuses\nThe path is /previous.\n")
        output = prediction()
        supported = ground(candidate, [hit], published, output)
        context_client = Mock()
        from test_data_gate import snapshot
        source = snapshot(hit.text).model_copy(update={"content_revision_id": hit.content_revision_id})
        context_client.clients.snapshots.return_value = [source]
        service = ExecutionService(Mock(), context_client, Mock(), 300)
        output.replacement_markdown = "# Statuses\nThe path is /current."
        result = service.replacement(payload, candidate, [hit], Authority(1, 1), output,
                                     supported.grounded_claims)
        self.assertIsNotNone(result)
        self.assertEqual(result.replacement_markdown, "# Statuses\nThe path is /current.\n")
        output.replacement_markdown += " This also supports admin access."
        self.assertIsNone(service.replacement(payload, candidate, [hit], Authority(1, 1), output,
                                              supported.grounded_claims))

    def test_confidence_cutoffs_and_invalid_components(self):
        for value, band in ((0.599999, "LOW"), (0.60, "MEDIUM"),
                            (0.849999, "MEDIUM"), (0.85, "HIGH")):
            with self.subTest(value=value):
                scored = confidence(value, value, value)
                self.assertEqual(scored.score, value)
                self.assertEqual(scored.band, band)
        for invalid, reason in ((None, "CONFIDENCE_COMPONENT_MISSING"),
                                (float("nan"), "CONFIDENCE_INVALID_COMPONENT"),
                                (float("inf"), "CONFIDENCE_INVALID_COMPONENT"),
                                (1.01, "CONFIDENCE_INVALID_COMPONENT"),
                                (-0.1, "CONFIDENCE_INVALID_COMPONENT"),
                                (True, "CONFIDENCE_INVALID_COMPONENT")):
            scored = confidence(1, 0.95, invalid)
            self.assertEqual(scored.band, "NOT_EVALUATED")
            self.assertIsNone(scored.score)
            self.assertIsNone(scored.model_self_score)
            self.assertEqual(scored.reason_codes, [reason])

    def test_similarity_uses_only_cited_context_and_never_rescues_an_unsupported_claim(self):
        for distance, similarity in ((0, 1.0), (0.5, 0.5), (1, 0.0), (2, 0.0)):
            self.assertEqual(normalize_similarity(distance), similarity)
        for invalid in (float("inf"), float("nan")):
            self.assertIsNone(normalize_similarity(invalid))

        candidate, hit, published = context(execution_payload(), distance=1)
        unrelated = hit.model_copy(update={"text": "Unrelated", "distance": 0, "chunk_id": uuid4()})
        assessed = ground(candidate, [hit, unrelated], published, prediction())
        self.assertEqual(assessed.confidence.semantic_similarity, 0)
        self.assertEqual(assessed.confidence.score, 0.685)
        self.assertEqual([citation.chunk_id for citation in assessed.context_refs], [hit.chunk_id])
        unsupported = ground(candidate, [hit, unrelated], published, prediction(context_ref=2))
        self.assertEqual(unsupported.confidence.band, "NOT_EVALUATED")
        self.assertIsNone(unsupported.confidence.score)
        corrupt = hit.model_copy(update={"distance": float("nan")})
        assessed = ground(candidate, [corrupt], published, prediction())
        self.assertEqual(assessed.confidence.reason_codes, ["CONFIDENCE_INVALID_SIMILARITY"])
        self.assertIsNone(assessed.context_refs[0].similarity)

    def test_provider_telemetry_only_keeps_valid_bounded_numbers(self):
        recorded = provider_timing({"load_duration": 950_500_000, "total_duration": 5_100_000_000,
                                    "prompt_eval_duration": -1, "eval_duration": 4_000_000_000,
                                    "prompt_eval_count": 720, "eval_count": True})
        self.assertEqual((recorded.total_ms, recorded.load_ms, recorded.generation_ms, recorded.prompt_tokens),
                         (5100, 950, 4000, 720))
        self.assertIsNone(recorded.prompt_eval_ms)
        self.assertIsNone(recorded.generated_tokens)

    def test_exact_get_token_and_wrong_operation_scope_caller_or_expiry(self):
        authority = object.__new__(WorkloadAuth)
        signing_key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        authority.signing_key = lambda _: signing_key.public_key()
        authority.issuer = "urn:livingdocs:s01"
        scope = execution_payload().scope
        path = "/internal/v1/ai/executions/" + str(uuid4()) + "/result"
        audience = "livingdocs-s05-internal"
        now = datetime.now(timezone.utc)
        claims = {
            "iss": authority.issuer, "aud": audience, "sub": "workload:s03", "jti": str(uuid4()),
            "iat": now, "nbf": now, "exp": now + timedelta(seconds=30),
            "http_method": "GET", "http_path": path, "operation": "ai:execution:result", "token_use": "service",
            "tenant_id": str(scope.tenant_id), "workspace_id": str(scope.workspace_id),
            "repository_connection_id": str(scope.repository_connection_id), "binding_revision": 2,
            "authz_revision": 3,
        }

        def decode(overrides, expected_scope=None):
            token = jwt.encode({**claims, **overrides}, signing_key, algorithm="RS256")
            return authority.decode(token, audience, "workload:s03", "ai:execution:result",
                                    path, expected_scope, method="GET")

        self.assertEqual(decode({}), (scope, Authority(2, 3)))
        for override in ({"aud": "livingdocs-s04-internal"}, {"sub": "workload:s05"}, {"http_method": "POST"},
                         {"http_path": path + "/cancel"}, {"operation": "ai:execution:status"},
                         {"token_use": "user"}, {"exp": now - timedelta(seconds=1)}, {"iss": "wrong-issuer"},
                         {"workspace_id": str(uuid4())}):
            with self.assertRaises(ContextFailure):
                decode(override, scope)

    def test_revoked_result_access_and_stale_token_fail_before_content_read(self):
        repo, auth = Mock(), Mock()
        payload = execution_payload()
        service = ExecutionService(repo, Mock(), auth, 300)
        auth.current.side_effect = ContextFailure(403, "WORKLOAD_SCOPE_DENIED")
        with self.assertRaises(ContextFailure):
            service.result(payload.scope, payload.execution_id, Authority(1, 1))
        repo.get.assert_not_called()
        auth.current.side_effect = None
        auth.current.return_value = ("safe-test-token", Authority(1, 2))
        with self.assertRaises(ContextFailure) as changed:
            service.result(payload.scope, payload.execution_id, Authority(1, 1))
        self.assertEqual(changed.exception.code, "AUTHORITY_CHANGED")
        repo.get.assert_not_called()

    def test_provider_never_uses_tools_and_rejects_schema_and_429(self):
        responses = iter((httpx.Response(200, json={"model": MODEL, "done": True, "done_reason": "stop",
                                                     "message": {"content": "{}"}}),
                          httpx.Response(429, json={})))
        digest = "a"*64

        def handle(request):
            if request.url.path == "/api/tags":
                return httpx.Response(200, json={"models": [{"name": MODEL, "digest": digest}]})
            import json
            body = json.loads(request.content)
            self.assertNotIn("tools", body)
            self.assertFalse(body["stream"])
            self.assertEqual(body["options"]["temperature"], 0.1)
            return next(responses)

        with httpx.Client(transport=httpx.MockTransport(handle)) as client:
            provider = object.__new__(OllamaExecutionClient)
            provider.transport = SimpleNamespace(http=client)
            provider.base, provider.digest = "https://ollama.test", digest
            for reason in ("INVALID_LLM_SCHEMA", "LLM_RATE_LIMITED"):
                with self.assertRaises(ContextFailure) as error:
                    provider.generate("SEMANTIC_ASSESSMENT", [{"candidateRef": 1}], lambda: 5, lambda: None)
                self.assertEqual(error.exception.code, reason)
