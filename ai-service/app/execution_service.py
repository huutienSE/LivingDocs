"""Admission, result readback and grounding for the C3 execution contract."""
from datetime import datetime, timezone
from decimal import Decimal
from hashlib import sha256
from math import isfinite

from .context_contracts import ContextFailure, ScopedRetrievalRequest, Target
from .data_gate import CHUNKING_VERSION, allowed_text, content_chunks, execution_evidence
from .execution_contracts import (Assessment, Citation, Confidence, ExecutionRequest, ExecutionResult,
                                  ExecutionState, GroundedClaim, PublishedStamp, SectionReplacement)
from .execution_repository import execution_view, fingerprint
from .workload_auth import Authority

PROMPT_VERSION = "s05-execution-prompt-v4"
SCHEMA_VERSION = "s05-execution-result-v1"
DATA_POLICY = "s05-execution-java-facts-v1"
CONFIDENCE_POLICY = "ld-dec-020-v1"


def stamp(row):
    return Authority(row["binding_revision"], row["authz_revision"])


def current_time():
    return datetime.now(timezone.utc)


def valid_component(value):
    return type(value) in (int, float) and isfinite(value) and 0 <= value <= 1


def normalize_similarity(cosine_distance):
    if type(cosine_distance) not in (int, float) or not isfinite(cosine_distance):
        return None
    return max(0.0, min(1.0, 1.0 - cosine_distance))


def confidence(grounding=None, similarity=None, self_score=None, *, reason=None):
    components = (grounding, similarity, self_score)
    if reason is None:
        if any(value is not None and not valid_component(value) for value in components):
            reason = "CONFIDENCE_INVALID_COMPONENT"
        elif any(value is None for value in components):
            reason = "CONFIDENCE_COMPONENT_MISSING"
    score, band = None, "NOT_EVALUATED"
    if reason is None:
        # Decimal arithmetic preserves the approved cutoffs for decimal-valued inputs.
        weights = (Decimal("0.55"), Decimal("0.30"), Decimal("0.15"))
        score = float(sum(weight * Decimal(str(value)) for weight, value in zip(weights, components, strict=True)))
        band = "HIGH" if score >= 0.85 else "MEDIUM" if score >= 0.60 else "LOW"
    safe = [value if valid_component(value) else None for value in components]
    return Confidence(score=score, band=band, policy_version=CONFIDENCE_POLICY,
                      grounding_match=safe[0], semantic_similarity=safe[1], model_self_score=safe[2],
                      reason_codes=[reason] if reason else [])


class ExecutionService:
    def __init__(self, repository, context, auth, max_duration):
        self.repository = repository
        self.context = context
        self.auth = auth
        self.max_duration = max_duration

    def require_current(self, scope, authority):
        _, current = self.auth.current(scope)
        authority.require_current(current)

    def admit(self, payload, key, authority, correlation):
        self.require_current(payload.scope, authority)
        digest = fingerprint(payload)
        row = self.repository.replay(payload, key, digest)
        if row is not None:
            return execution_view(row)
        if payload.source_binding.binding_revision != authority.binding_revision:
            raise ContextFailure(409, "SOURCE_BINDING_REVISION_CHANGED")
        remaining = (payload.deadline_at - current_time()).total_seconds()
        if not 0 < remaining <= self.max_duration:
            raise ContextFailure(422, "INVALID_EXECUTION_DEADLINE")
        execution_evidence(payload)
        return execution_view(self.repository.admit(payload, key, digest, authority, correlation))

    def status(self, scope, execution_id, authority):
        self.require_current(scope, authority)
        return execution_view(self.repository.get(scope, execution_id))

    def result(self, scope, execution_id, authority):
        self.require_current(scope, authority)
        row = self.repository.get(scope, execution_id)
        if ExecutionState(row["status"]).pending:
            raise ContextFailure(409, "EXECUTION_NOT_READY")
        if row["result"] is None:
            raise ContextFailure(409, "EXECUTION_RESULT_UNAVAILABLE")
        stamp(row).require_current(authority)
        result = ExecutionResult.model_validate(row["result"])
        payload = ExecutionRequest.model_validate(row["request"])
        if self.snapshots(payload, authority) != result.published_targets:
            raise ContextFailure(409, "PUBLISHED_SNAPSHOT_CHANGED")
        return result

    def cancel(self, scope, execution_id, authority, reason):
        self.require_current(scope, authority)
        return execution_view(self.repository.cancel(scope, execution_id, reason))

    def snapshots(self, payload, authority):
        docs = {item.document_id: item for item in payload.candidates}
        snapshots = self.context.clients.snapshots(payload.scope, list(docs), authority)
        result = []
        for snapshot in snapshots:
            target = docs[snapshot.document_id]
            if (snapshot.document_version_id != target.document_version_id
                    or snapshot.source_sha != target.document_bound_sha):
                raise ContextFailure(409, "PUBLISHED_SNAPSHOT_CHANGED")
            result.append(PublishedStamp(
                document_id=snapshot.document_id, document_version_id=snapshot.document_version_id,
                content_revision_id=snapshot.content_revision_id, snapshot_fingerprint=snapshot.snapshot_fingerprint,
                source_sha=snapshot.source_sha,
            ))
        return result

    def evidence_for(self, payload, candidate, authority, published):
        # Only deterministic identifiers enter the retrieval query. Data Gate runs again in PR1.
        query = " ".join(f"{fact.symbol} {fact.facet}" for fact in candidate.source_facts)
        allowed_text(query, 4096)
        response = self.context.retrieve(ScopedRetrievalRequest(
            scope=payload.scope, targets=[Target(document_id=candidate.document_id,
                                                 document_version_id=candidate.document_version_id)],
            query_text=query, top_k=8,
        ), authority)
        if any(entry.status == "NOT_INDEXED" for entry in response.coverage):
            return [], "INDEX_SYNC_REQUIRED"
        hits = []
        for hit in response.context_refs:
            if (hit.content_revision_id == published.content_revision_id and hit.content_hash
                    and hit.section_path == candidate.section_path and hit.source_sha == published.source_sha):
                hits.append(hit)
        return hits, None if hits else "INSUFFICIENT_CONTEXT_COVERAGE"

    def replacement(self, payload, candidate, hits, authority, model, grounded):
        if payload.task_kind != "DOCUMENT_UPDATE_SUGGESTION" or not model.replacement_markdown:
            return None
        text = model.replacement_markdown
        allowed_text(text, 2048)
        if model.verdict != "BEHAVIOR_MISMATCH" or not all(claim.observed_value in text for claim in grounded):
            return None
        if not candidate.section_path or len(hits) != 1:
            return None
        snapshot, = self.context.clients.snapshots(
            payload.scope, [candidate.document_id], authority, candidate.document_version_id,
        )
        chunks = [chunk for chunk in content_chunks(snapshot) if chunk.section_path == candidate.section_path]
        hit = hits[0]
        if (len(chunks) != 1 or chunks[0].text != hit.text or snapshot.content_revision_id != hit.content_revision_id):
            return None
        expected = hit.text
        facts = {fact.evidence_id: fact for fact in candidate.source_facts}
        for claim in grounded:
            before = facts[claim.evidence_id].before
            quote = claim.document_quote
            if (before is None or before.value not in quote or quote.count(before.value) != 1
                    or expected.count(quote) != 1):
                return None
            expected = expected.replace(quote, quote.replace(before.value, claim.observed_value, 1), 1)
        if (text.rstrip("\n") != expected.rstrip("\n")
                or expected.splitlines()[0] != hit.text.splitlines()[0]):
            return None
        return SectionReplacement(
            base_document_version_id=hit.document_version_id, base_content_revision_id=hit.content_revision_id,
            base_content_hash=hit.content_hash, section_path=hit.section_path, base_chunk_id=hit.chunk_id,
            base_chunk_ordinal=hit.chunk_ordinal, base_section_sha256=sha256(hit.text.encode()).hexdigest(),
            replacement_markdown=expected,
        )


def inconclusive(candidate, reason, hits=(), published=None):
    return build_assessment(candidate, "INCONCLUSIVE", reason=reason, hits=hits, published=published,
                            confidence_value=confidence(reason=reason))


def build_assessment(candidate, verdict, *, reason=None, rationale=None, claims=(), hits=(),
                     published=None, confidence_value, suggestion=None):
    citations = [Citation(
        chunk_id=hit.chunk_id, document_id=hit.document_id, document_version_id=hit.document_version_id,
        content_revision_id=hit.content_revision_id, source_sha=hit.source_sha, content_hash=hit.content_hash,
        snapshot_fingerprint=published.snapshot_fingerprint, section_path=hit.section_path,
        chunk_ordinal=hit.chunk_ordinal, embedding_model_version=hit.embedding_model_version,
        similarity=normalize_similarity(hit.distance),
    ) for hit in hits]
    return Assessment(
        candidate_id=candidate.candidate_id, document_id=candidate.document_id,
        document_version_id=candidate.document_version_id, document_bound_sha=candidate.document_bound_sha,
        binding_id=candidate.binding_id, claim_id=candidate.claim_id, section_path=candidate.section_path,
        verdict=verdict, reason_code=reason, rationale=rationale, grounded_claims=list(claims),
        source_facts=candidate.source_facts,
        context_refs=citations, confidence=confidence_value, suggestion=suggestion,
    )


def provider_candidate(candidate, hits, number):
    facts = []
    for ref, fact in enumerate(candidate.source_facts, 1):
        before = fact.before.model_dump(mode="json", exclude_none=True) if fact.before else None
        after = fact.after.model_dump(mode="json", exclude_none=True) if fact.after else None
        if fact.facet == "API_ROUTE":
            # The server pins commit SHA before inference. Route comparisons use the verified literals.
            for side in (before, after):
                if side is not None:
                    side.pop("sha", None)
        facts.append({"factRef": ref, "path": fact.path, "symbol": fact.symbol, "facet": fact.facet,
                      "before": before, "after": after})
    return {"candidateRef": number, "facts": facts,
            "context": [{"contextRef": ref, "text": hit.text} for ref, hit in enumerate(hits, 1)]}


def ground(candidate, hits, published, model):
    """Validate claims against exact source values and quotes; free-text reasoning remains advisory."""
    if model.verdict == "INCONCLUSIVE":
        return inconclusive(candidate, "MODEL_INCONCLUSIVE", hits, published)
    if not model.claims:
        return inconclusive(candidate, "MANDATORY_EVIDENCE_MISSING", hits, published)
    grounded = []
    seen = set()
    cited = {}
    for claim in model.claims:
        if claim.fact_ref > len(candidate.source_facts) or claim.context_ref > len(hits):
            raise ContextFailure(422, "INVALID_MODEL_CITATION")
        fact = candidate.source_facts[claim.fact_ref - 1]
        hit = hits[claim.context_ref - 1]
        if (claim.fact_ref in seen or not fact.after or claim.observed_value != fact.after.value
                or claim.document_quote not in hit.text):
            return inconclusive(candidate, "CLAIM_NOT_SUPPORTED", hits, published)
        # A mismatch needs a demonstrable old-to-new fact. A consistent claim needs a literal match.
        if model.verdict == "BEHAVIOR_MISMATCH":
            if (not fact.before or fact.before.value == fact.after.value
                    or fact.before.value not in claim.document_quote or fact.after.value in claim.document_quote):
                return inconclusive(candidate, "CLAIM_NOT_SUPPORTED", hits, published)
        elif fact.after.value not in claim.document_quote:
            return inconclusive(candidate, "CLAIM_NOT_SUPPORTED", hits, published)
        allowed_text(claim.observed_value, 800)
        allowed_text(claim.document_quote, 800)
        seen.add(claim.fact_ref)
        cited[hit.chunk_id] = hit
        grounded.append(GroundedClaim(evidence_id=fact.evidence_id, chunk_id=hit.chunk_id,
                                     observed_value=claim.observed_value, document_quote=claim.document_quote))
    if len(seen) != len(candidate.source_facts):
        return inconclusive(candidate, "MANDATORY_EVIDENCE_MISSING", hits, published)
    allowed_text(model.rationale, 1200)
    similarities = [normalize_similarity(hit.distance) for hit in cited.values()]
    invalid_similarity = any(value is None for value in similarities)
    average = None if invalid_similarity else sum(similarities) / len(similarities)
    metrics = confidence(len(seen) / len(candidate.source_facts), average, model.model_confidence,
                         reason="CONFIDENCE_INVALID_SIMILARITY" if invalid_similarity else None)
    verified_rationale = (
        "Verified source facts differ from the cited Published text."
        if model.verdict == "BEHAVIOR_MISMATCH"
        else "Verified source facts match the cited Published text."
    )
    return build_assessment(candidate, model.verdict, rationale=verified_rationale, claims=grounded,
                            hits=cited.values(), published=published, confidence_value=metrics)
