"""Single execution worker with PostgreSQL lease fencing and bounded retries."""
import json
import logging
import os
import signal
from threading import Event
from time import monotonic, sleep

from prometheus_client import Counter, start_http_server
from psycopg import Error as DatabaseError
from psycopg_pool import PoolTimeout

from .context_contracts import ContextFailure
from .data_gate import CHUNKING_VERSION, execution_evidence, is_chain
from .execution_contracts import ChainDecision, ExecutionRequest, ExecutionResult
from .execution_service import (BEHAVIOR_PROMPT_VERSION, CHAIN_PROMPT_VERSION, PROMPT_VERSION, SCHEMA_VERSION,
                                chain_assessment, data_policy_for,
                                current_time, ground, inconclusive, provider_candidate, stamp)
from .llm_client import MAX_PROMPT_BYTES, MODEL

LOG = logging.getLogger(__name__)
OUTCOMES = Counter("livingdocs_ai_execution_worker_outcomes_total", "S05 execution transition outcomes", ["status"])


class ExecutionWorker:
    def __init__(self, service, provider):
        self.service = service
        self.repository = service.repository
        self.provider = provider

    def one(self):
        claim = self.repository.claim()
        if claim is None:
            return False
        scope, job = claim
        try:
            self.execute(scope, job)
        except ContextFailure as failure:
            self.handle_failure(scope, job, failure)
        return True

    def finish(self, scope, job, status, reason=None, result=None, delay=0):
        committed = self.repository.finish(scope, job, status, reason, result, delay)
        if committed:
            OUTCOMES.labels(status).inc()
            LOG.info("S05 execution transitioned executionId=%s correlationId=%s state=%s reason=%s",
                     job["execution_id"], job["correlation_id"], status, reason or "-")
        return committed

    def handle_failure(self, scope, job, failure):
        if failure.code in {"EXECUTION_CLAIM_LOST", "EXECUTION_DEADLINE_EXHAUSTED"}:
            return
        if failure.code in {"PUBLISHED_SNAPSHOT_CHANGED", "AUTHORITY_CHANGED",
                            "WORKLOAD_SCOPE_DENIED", "DOCUMENT_NOT_FOUND"}:
            self.finish(scope, job, "STALE", failure.code)
        elif failure.code in {"AI_POLICY_BLOCKED", "CONTENT_LIMIT_EXCEEDED"}:
            self.finish(scope, job, "BLOCKED", failure.code)
        else:
            delay = min(30, 2 ** job["attempts"])
            budget = job["request"]["providerAttemptBudget"]
            if (failure.status in (429, 503) and failure.code not in {"EMBEDDING_MODEL_MISMATCH", "EMBEDDING_INVALID_RESULT"}
                    and job["attempts"] < budget):
                if self.finish(scope, job, "QUEUED", failure.code, delay=delay):
                    return
            terminal = "TIMED_OUT" if failure.code == "LLM_TIMEOUT" else "FAILED"
            self.finish(scope, job, terminal, failure.code)

    def execute(self, scope, job):
        payload = ExecutionRequest.model_validate(job["request"])
        if payload.scope != scope:
            raise ContextFailure(422, "INVALID_PINNED_EXECUTION")
        if job["attempts"] > payload.provider_attempt_budget:
            self.finish(scope, job, "FAILED", "EXECUTION_RETRY_EXHAUSTED")
            return
        authority = stamp(job)

        def budget():
            return (min(job["deadline_at"], job["lease_until"]) - current_time()).total_seconds()

        def remaining():
            seconds = budget()
            if seconds <= 0:
                raise ContextFailure(409, "EXECUTION_DEADLINE_EXHAUSTED")
            return seconds

        def guard():
            remaining()
            if not self.repository.owns(scope, job):
                raise ContextFailure(409, "EXECUTION_CLAIM_LOST")
            self.service.require_current(scope, authority)

        guard()
        execution_evidence(payload)
        snapshots = self.service.snapshots(payload, authority)
        published = {item.document_id: item for item in snapshots}
        retrieval_start = monotonic()
        evidence = []
        for candidate in payload.candidates:
            guard()
            evidence.append(self.service.evidence_for(payload, candidate, authority, published[candidate.document_id]))

        LOG.info("S05 executionId=%s retrievalMs=%d remainingMs=%d", payload.execution_id,
                 (monotonic() - retrieval_start) * 1000, budget() * 1000)
        elapsed, timing = None, None
        if any(reason is not None for _, reason in evidence):
            assessments = [inconclusive(candidate, reason or "INCOMPLETE_EXECUTION_COVERAGE", hits,
                                        published[candidate.document_id])
                           for candidate, (hits, reason) in zip(payload.candidates, evidence, strict=True)]
        else:
            mapped = [provider_candidate(candidate, hits, no)
                      for no, (candidate, (hits, _)) in enumerate(zip(payload.candidates, evidence, strict=True), 1)]

            def before_send():
                guard()
                if self.service.snapshots(payload, authority) != snapshots:
                    raise ContextFailure(409, "PUBLISHED_SNAPSHOT_CHANGED")
                guard()

            if is_chain(payload.candidates[0]) and not mapped[0]["quotes"]:
                assessments = [inconclusive(payload.candidates[0], "NO_VERIFIED_EDIT_TARGET",
                                            evidence[0][0], published[payload.candidates[0].document_id])]
            elif self.prompt_oversized(payload, mapped):
                assessments = [inconclusive(candidate, "CONTEXT_BUDGET_EXCEEDED", hits,
                                            published[candidate.document_id])
                               for candidate, (hits, _) in zip(payload.candidates, evidence, strict=True)]
            else:
                provider_start = monotonic()
                outcome = "INTERRUPTED"
                try:
                    result, elapsed, timing = self.provider.generate(payload.task_kind, mapped, remaining, before_send)
                    outcome = "COMPLETED"
                except ContextFailure as failure:
                    outcome = failure.code
                    raise
                finally:
                    LOG.info("S05 executionId=%s providerPhaseMs=%d remainingMs=%d outcome=%s",
                             payload.execution_id, (monotonic() - provider_start) * 1000, budget() * 1000, outcome)
                assessments = self.validate_assessments(payload, evidence, published, authority, result)

        guard()
        if self.service.snapshots(payload, authority) != snapshots:
            raise ContextFailure(409, "PUBLISHED_SNAPSHOT_CHANGED")
        guard()
        complete = all(item.verdict != "INCONCLUSIVE" for item in assessments)
        outcome = ExecutionResult(
            execution_id=payload.execution_id, job_id=payload.job_id, attempt_id=payload.attempt_id,
            task_kind=payload.task_kind, scope=scope, source_binding=payload.source_binding,
            outcome="ASSESSED" if complete else "INCONCLUSIVE", assessments=assessments,
            published_targets=snapshots, model=MODEL, model_digest="sha256:" + self.provider.digest,
            prompt_version=(CHAIN_PROMPT_VERSION if is_chain(payload.candidates[0]) else
                            BEHAVIOR_PROMPT_VERSION if any(f.facet == "BEHAVIOR" for c in payload.candidates
                                                           for f in c.source_facts) else PROMPT_VERSION),
            schema_version=SCHEMA_VERSION, data_policy_version=data_policy_for(payload),
            chunking_version=CHUNKING_VERSION, embedding_model_version=self.service.context.clients.model_version,
            provider_duration_ms=elapsed, provider_timing=timing, completed_at=current_time(),
        )
        reason = None if complete else next(item.reason_code for item in assessments if item.reason_code)
        self.finish(scope, job, "SUCCEEDED" if complete else "INCONCLUSIVE", reason, outcome)

    @staticmethod
    def prompt_oversized(payload, candidates):
        return len(json.dumps({"task": payload.task_kind, "candidates": candidates},
                              ensure_ascii=False, separators=(",", ":")).encode()) > MAX_PROMPT_BYTES

    def validate_assessments(self, payload, evidence, published, authority, output):
        if is_chain(payload.candidates[0]):
            if not isinstance(output, ChainDecision) or len(payload.candidates) != 1:
                raise ContextFailure(422, "INVALID_MODEL_CANDIDATE")
            candidate = payload.candidates[0]
            hits, _ = evidence[0]
            target = published[candidate.document_id]
            assessment = chain_assessment(candidate, hits, target, output)
            LOG.info("Chain execution=%s verdict=%s edits=%d grounding=%s", payload.execution_id,
                     output.verdict, len(output.grounded_edits), assessment.reason_code or "ACCEPTED")
            if assessment.verdict != "INCONCLUSIVE":
                assessment.suggestion = self.service.replacement(payload, candidate, hits, authority, output,
                                                                 assessment.grounded_claims)
                if assessment.suggestion is None:
                    LOG.info("Chain execution=%s replacement=REJECTED", payload.execution_id)
                    return [inconclusive(candidate, "NO_VERIFIED_SECTION_REPLACEMENT", hits, target)]
            return [assessment]
        by_candidate = {item.candidate_ref: item for item in output.assessments}
        if (len(output.assessments) != len(by_candidate)
                or set(by_candidate) != set(range(1, len(payload.candidates) + 1))):
            raise ContextFailure(422, "INVALID_MODEL_CANDIDATE")
        assessments = []
        for no, (candidate, (hits, _)) in enumerate(zip(payload.candidates, evidence, strict=True), 1):
            model = by_candidate[no]
            if any(claim.fact_ref > len(candidate.source_facts) or claim.context_ref > len(hits)
                   for claim in model.claims):
                raise ContextFailure(422, "INVALID_MODEL_CITATION")
            assessment = ground(candidate, hits, published[candidate.document_id], model)
            if assessment.verdict != "INCONCLUSIVE":
                assessment.suggestion = self.service.replacement(payload, candidate, hits, authority, model,
                                                                  assessment.grounded_claims)
                if payload.task_kind == "DOCUMENT_UPDATE_SUGGESTION" and assessment.suggestion is None:
                    assessment.reason_code = "NO_VERIFIED_SECTION_REPLACEMENT"
            assessments.append(assessment)
        return assessments


def main():
    from .main import create_runtime

    if os.getenv("S05_EXECUTION_ENABLED", "false") != "true":
        raise SystemExit("Enable S05_EXECUTION_ENABLED for the execution worker")
    logging.basicConfig(level=logging.INFO)
    stop = Event()
    signal.signal(signal.SIGINT, lambda *_: stop.set())
    signal.signal(signal.SIGTERM, lambda *_: stop.set())
    runtime = create_runtime("ld_s05_execution_worker")
    try:
        worker = ExecutionWorker(runtime.executions, runtime.provider)
        start_http_server(int(os.getenv("S05_EXECUTION_METRICS_PORT", "8002")))
        while not stop.is_set():
            try:
                if not worker.one():
                    stop.wait(0.5)
            except (DatabaseError, PoolTimeout):
                LOG.warning("S05 execution store unavailable; worker will resume")
                sleep(2)
    finally:
        runtime.close()


if __name__ == "__main__":
    main()
