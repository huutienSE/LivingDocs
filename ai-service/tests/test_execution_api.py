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
    def test_verified_chain_generates_cited_edits_and_rejects_unrelated_changes(self):
        from app.execution_contracts import ChainDecision, SupportLocator
        from app.execution_service import chain_assessment, provider_candidate
        from app.data_gate import CHAIN_VALUES
        from app.execution_worker import ExecutionWorker
        from test_data_gate import snapshot
        payload = execution_payload()
        payload.task_kind = "DOCUMENT_UPDATE_SUGGESTION"
        payload.source_binding.target_kind = "PULL_REQUEST"
        text = ("# Statuses\n\nOn page load, the client creates a new basket. Keep this. "
                "It does not find an unfinished basket or restore data. "
                "On return, the client uses a new basket ID.\n")
        candidate, hit, published = context(payload, text)
        source = snapshot(text, content_revision_id=hit.content_revision_id)
        hit.content_hash = source.content_hash
        stub = candidate.source_facts[0]
        facts = []
        for i, action in enumerate(CHAIN_VALUES):
            f = stub.model_copy(deep=True)
            f.path, f.symbol, f.facet = ("ui.jsx" if i < 6 else "Cart.java"), "cart.create", "BEHAVIOR"
            f.evidence_id = f"e{i}"
            f.before.value, f.after.value = "REACT_EFFECT", action
            for side in (f.before, f.after):
                side.start_line = side.end_line = 2
                side.signature = None
            if i:
                f.before = None
            facts.append(f)
        def loc(i):
            return SupportLocator(path=facts[i].path, symbol=facts[i].symbol, sha=facts[i].after.sha,
                                  start_line=2, end_line=2)
        for f, refs in zip(facts, [[], [1, 2, 6], [1, 0], [7], [3], [4], [6, 6, 7], [7]], strict=True):
            f.supports = [loc(i) for i in refs]
        candidate.source_facts = facts
        execution_evidence(payload)
        mapped = provider_candidate(candidate, [hit], 1)
        self.assertFalse(ExecutionWorker.prompt_oversized(payload, [mapped]))
        self.assertEqual([q["quoteRef"] for q in mapped["quotes"]], [1, 3, 4])
        decision = ChainDecision(verdict="BEHAVIOR_MISMATCH", grounded_edits=[
            {"quoteRef": 1, "replacementMarkdown": "On load the app checks for an unfinished basket to resume or create a new one."},
            {"quoteRef": 3, "replacementMarkdown": "It restores saved data and selects the first missing item, or the last item if complete."},
            {"quoteRef": 4, "replacementMarkdown": "On return, resuming uses the existing basket ID."},
        ], model_confidence=0.8)
        self.assertIn("saved", mapped["facts"][3]["restore"])
        self.assertIn("identifier", mapped["facts"][3]["observation"])
        self.assert_chain_prompt(mapped, payload.task_kind)
        client = Mock()
        client.clients.snapshots.return_value = [source]
        worker = ExecutionWorker(ExecutionService(Mock(), client, Mock(), 300), Mock())
        result, = worker.validate_assessments(payload, [([hit], None)], {candidate.document_id: published},
                                              Authority(1, 1), decision)
        self.assertEqual(len(result.grounded_claims), 8)
        self.assertIn("Keep this.", result.suggestion.replacement_markdown)
        self.assertIn("first missing item", result.suggestion.replacement_markdown)
        for missing in (0, 1, 2):
            partial = decision.model_copy(deep=True)
            partial.grounded_edits.pop(missing)
            self.assertEqual(chain_assessment(candidate, [hit], published, partial).verdict, "INCONCLUSIVE")
        refused = decision.model_copy(update={"verdict": "INCONCLUSIVE"})
        self.assertEqual(chain_assessment(candidate, [hit], published, refused).verdict, "INCONCLUSIVE")
        stale = hit.model_copy(update={"content_hash": "0" * 64})
        self.assertIsNone(worker.service.replacement(payload, candidate, [stale], Authority(1, 1),
                                                     decision, result.grounded_claims))
        self.assertIsNone(result.suggestion.behavioral_edits)
        tracked = payload.model_copy(deep=True)
        tracked.source_binding.target_kind = "TRACKED_BRANCH"
        current, = tracked.candidates
        current.binding_id = str(uuid4())
        current.claim_id = "link:" + current.binding_id
        tracked = ExecutionRequest.model_validate(tracked.model_dump())
        execution_evidence(tracked)
        official, = worker.validate_assessments(tracked, [([hit], None)], {candidate.document_id: published},
                                                Authority(1, 1), decision)
        edits = official.suggestion.behavioral_edits
        self.assertEqual(len(edits), 3)
        self.assertEqual({i for edit in edits for i in edit.evidence_ids}, {f.evidence_id for f in facts})
        self.assertEqual(official.suggestion.replacement_markdown, result.suggestion.replacement_markdown)
        for field, value in (("claim_id", "link:wrong"), ("document_bound_sha", "d" * 40)):
            invalid = tracked.model_copy(deep=True)
            setattr(invalid.candidates[0], field, value)
            with self.assertRaises(ContextFailure):
                execution_evidence(invalid)
        original = decision.grounded_edits[1]
        for invalid in ("[click](javascript:alert)", "The app deletes items.",
                        original.replacement_markdown + " Admin access is guaranteed.",
                        original.replacement_markdown + "\\n# heading"):
            changed = decision.model_copy(deep=True)
            changed.grounded_edits[1].replacement_markdown = invalid
            self.assertEqual(chain_assessment(candidate, [hit], published, changed).verdict, "INCONCLUSIVE")
        duplicate = decision.model_copy(deep=True)
        duplicate.grounded_edits[1].quote_ref = 1
        self.assertEqual(chain_assessment(candidate, [hit], published, duplicate).verdict, "INCONCLUSIVE")
        decision.grounded_edits[1].quote_ref = 2
        self.assertEqual(chain_assessment(candidate, [hit], published, decision).verdict, "INCONCLUSIVE")
        facts[2].supports[0].sha = "0" * 40
        with self.assertRaises(ContextFailure):
            execution_evidence(payload)
        facts[2].supports[0] = loc(1)
        payload.source_binding.target_kind = "TRACKED_BRANCH"
        with self.assertRaises(ContextFailure):
            execution_evidence(payload)

    def assert_chain_prompt(self, mapped, task_kind):
        import json

        digest = "b" * 64

        def handle(request):
            if request.url.path == "/api/tags":
                return httpx.Response(200, json={"models": [{"name": MODEL, "digest": digest}]})
            body = json.loads(request.content)
            self.assertNotIn("tools", body)
            edits = json.loads(body["messages"][1]["content"])
            self.assertEqual([q["quoteRef"] for q in edits], [1, 3, 4])
            self.assertNotIn("creates a new basket", body["messages"][1]["content"])
            self.assertIn("Restore saved entries then select", edits[1]["after"][0])
            self.assertIn("existing identifier", edits[2]["after"][1])
            refusal = {"groundedEdits": [], "verdict": "INCONCLUSIVE", "modelConfidence": 0.1}
            return httpx.Response(200, json={"model": MODEL, "done": True, "done_reason": "stop",
                                             "message": {"content": json.dumps(refusal)}})

        with httpx.Client(transport=httpx.MockTransport(handle)) as client:
            provider = object.__new__(OllamaExecutionClient)
            provider.transport = SimpleNamespace(http=client)
            provider.base, provider.digest = "https://ollama.test", digest
            decision, _, _ = provider.generate(task_kind, [mapped], lambda: 5, lambda: None)
            self.assertEqual(decision.verdict, "INCONCLUSIVE")

    def test_grounded_prose_preserves_emphasis_and_rejects_negation(self):
        from app.data_gate import safe_edit
        from app.execution_service import supported_change

        old = "Khi mở trang, ứng dụng **tạo giỏ mới**."
        new = "Khi mở trang, ứng dụng tìm giỏ đang dở để tiếp tục hoặc **tạo giỏ mới**."
        self.assertTrue(safe_edit(old, new))
        self.assertTrue(supported_change("entry", old, new))
        self.assertFalse(safe_edit(old, new.replace("**", "")))
        self.assertFalse(safe_edit(old, old))
        self.assertFalse(safe_edit(old, new + " Tự động nộp."))
        self.assertFalse(supported_change("entry", old, new.replace("tìm", "không tìm")))
        self.assertFalse(supported_change("identity", "Khi quay lại, dùng mã mới.",
                                          "Khi tiếp tục, dùng lại mã cũ hoặc tạo mã mới."))

    def test_behavior_replaces_only_the_trigger_in_a_pinned_section(self):
        from test_data_gate import snapshot
        for symbol, quote, phrase in (
            ("billing.start", "Khi màn hình thanh toán được mở hoặc tải lại, frontend gọi luồng khởi tạo **hóa đơn**.",
             "Trong hàm xử lý sự kiện trên giao diện"),
            ("catalog.loadItems", "On page load, the client loads the **catalog**.", "In a UI event handler"),
        ):
            payload = execution_payload()
            payload.task_kind = "DOCUMENT_UPDATE_SUGGESTION"
            payload.source_binding.target_kind = "PULL_REQUEST"
            candidate, hit, published = context(payload, f"# Statuses\n\n{quote} Other text.\n")
            fact = candidate.source_facts[0]
            fact.path, fact.symbol, fact.facet = "src/Screen.jsx", symbol, "BEHAVIOR"
            fact.before.value, fact.after.value = "REACT_EFFECT", "JSX_CALLBACK"
            for side in (fact.before, fact.after):
                side.start_line = side.end_line = 12
                side.signature = None
            execution_evidence(payload)
            model = prediction(quote=quote, value="JSX_CALLBACK")
            assessment = ground(candidate, [hit], published, model)
            self.assertEqual(assessment.verdict, "BEHAVIOR_MISMATCH")
            client = Mock()
            source = snapshot(hit.text).model_copy(update={"content_revision_id": hit.content_revision_id})
            client.clients.snapshots.return_value = [source]
            service = ExecutionService(Mock(), client, Mock(), 300)
            def replace(text):
                model.replacement_markdown = text
                return service.replacement(payload, candidate, [hit], Authority(1, 1), model, assessment.grounded_claims)
            self.assertEqual(replace(phrase).replacement_markdown, hit.text.replace(quote.split(",")[0], phrase))
            self.assertIsNone(replace(phrase + " and restores saved answers"))
            self.assertIsNone(replace(hit.text.replace("Other text.", "Changed.")))
            client.clients.snapshots.return_value = [source.model_copy(update={"content_revision_id": uuid4()})]
            self.assertIsNone(replace(phrase))
            for text in (hit.text + quote, hit.text.replace(quote, ""), hit.text.replace(quote, "If ready, " + quote)):
                self.assertEqual(ground(candidate, [hit.model_copy(update={"text": text})], published, model).verdict,
                                 "INCONCLUSIVE")
            fact.symbol = "billing.delete"
            self.assertEqual(ground(candidate, [hit], published, model).verdict, "INCONCLUSIVE")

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

    def test_js_trigger_fact_requires_preview_range_and_production_path(self):
        payload = execution_payload()
        payload.source_binding.target_kind = "PULL_REQUEST"
        fact = payload.candidates[0].source_facts[0]
        fact.path = "src/ui/Invoice.jsx"
        fact.symbol = "invoice.open"
        fact.facet = "BEHAVIOR"
        fact.before.value = "REACT_EFFECT"
        fact.after.value = "JSX_CALLBACK"
        for side in (fact.before, fact.after):
            side.start_line = side.end_line = 2
            side.signature = None
        execution_evidence(payload)
        fact.path = "src/ui/Invoice.test.jsx"
        with self.assertRaises(ContextFailure):
            execution_evidence(payload)
        fact.path = "src/ui/Invoice.jsx"
        fact.after.end_line = None
        with self.assertRaises(ContextFailure):
            execution_evidence(payload)
        fact.after.end_line = 2
        payload.source_binding.target_kind = "TRACKED_BRANCH"
        with self.assertRaises(ContextFailure):
            execution_evidence(payload)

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

    def test_thread_override_is_bounded_and_chain_only(self):
        import os
        from unittest.mock import patch
        from app.llm_client import inference_options

        baseline = {"temperature": 0.1, "seed": 42, "num_ctx": 8192, "num_predict": 768}
        with patch.dict(os.environ):
            os.environ.pop("S05_CHAIN_NUM_THREADS", None)
            self.assertEqual(inference_options(True), dict(baseline, num_thread=6))
            self.assertEqual(inference_options(False), baseline)
        for threads in ("auto", "4", "6", "8", "0", "64", "invalid"):
            with self.subTest(threads=threads), patch.dict(os.environ, S05_CHAIN_NUM_THREADS=threads):
                self.assertEqual(inference_options(False), baseline)
                if threads == "auto":
                    self.assertEqual(inference_options(True), baseline)
                elif threads in ("4", "6", "8"):
                    self.assertEqual(inference_options(True), dict(baseline, num_thread=int(threads)))
                else:
                    with self.assertRaises(ContextFailure):
                        inference_options(True)

    def test_provider_timeout_preserves_failure_code_and_deadline(self):
        def handle(request):
            if request.url.path == "/api/tags":
                return httpx.Response(200, json={"models": [{"name": MODEL, "digest": "a" * 64}]})
            self.assertEqual(request.extensions["timeout"]["read"], 2)
            raise httpx.ReadTimeout("deadline", request=request)

        with httpx.Client(transport=httpx.MockTransport(handle)) as client:
            provider = object.__new__(OllamaExecutionClient)
            provider.transport = SimpleNamespace(http=client)
            provider.base, provider.digest = "https://ollama.test", "a" * 64
            with self.assertRaises(ContextFailure) as error:
                provider.generate("SEMANTIC_ASSESSMENT", [{"candidateRef": 1}], lambda: 2, lambda: None)
            self.assertEqual(error.exception.code, "LLM_TIMEOUT")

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
