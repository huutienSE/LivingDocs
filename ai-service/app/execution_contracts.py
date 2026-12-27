"""The S03/S05 execution contract and the narrower model-output schema."""
from datetime import datetime, timezone
from enum import StrEnum
from typing import Annotated, Literal
from uuid import UUID

from pydantic import AwareDatetime, Field, model_serializer, model_validator

from .context_contracts import Contract, Scope, Target

Ref = Annotated[str, Field(min_length=1, max_length=128, pattern=r"^[A-Za-z0-9._:-]+$")]
Sha = Annotated[str, Field(pattern=r"^[0-9a-f]{40}$")]
UnitScore = Annotated[float, Field(strict=True, ge=0, le=1, allow_inf_nan=False)]
EvidenceValue = Annotated[str, Field(min_length=1, max_length=400)]
Section = Annotated[list[Annotated[str, Field(min_length=1, max_length=160)]], Field(max_length=6)]


class ExecutionState(StrEnum):
    QUEUED = "QUEUED"
    RUNNING = "RUNNING"
    SUCCEEDED = "SUCCEEDED"
    INCONCLUSIVE = "INCONCLUSIVE"
    BLOCKED = "BLOCKED"
    FAILED = "FAILED"
    TIMED_OUT = "TIMED_OUT"
    CANCELLED = "CANCELLED"
    STALE = "STALE"

    @property
    def pending(self):
        return self in (self.QUEUED, self.RUNNING)


TaskKind = Literal["SEMANTIC_ASSESSMENT", "DOCUMENT_UPDATE_SUGGESTION"]
Verdict = Literal["BEHAVIOR_MISMATCH", "BEHAVIOR_CONSISTENT", "INCONCLUSIVE"]


class SourceBinding(Contract):
    target_kind: Literal["TRACKED_BRANCH", "PULL_REQUEST"]
    target_ref: Annotated[str, Field(min_length=1, max_length=255)]
    head_sha: Sha
    comparison_sha: Sha | None = None
    pr_base_sha: Sha | None = None
    binding_revision: Annotated[int, Field(strict=True, gt=0, lt=2**63)]
    policy_revision: Annotated[int, Field(strict=True, gt=0, lt=2**63)]
    config_revision: Annotated[str, Field(pattern=r"^v1:[1-9][0-9]*:[1-9][0-9]*$")]
    target_generation: Annotated[int, Field(strict=True, gt=0, lt=2**63)]

    @model_validator(mode="after")
    def validate_target(self):
        if self.target_kind == "TRACKED_BRANCH" and not self.target_ref.startswith("refs/heads/"):
            raise ValueError("Expected a tracked ref")
        if self.target_kind == "PULL_REQUEST" and (not self.target_ref.isascii()
                or not self.target_ref.isdigit() or self.target_ref.startswith("0")):
            raise ValueError("Expected a canonical pull request number")
        if (self.target_kind == "PULL_REQUEST") != (self.pr_base_sha is not None):
            raise ValueError("PR base SHA is specifically required for PR targets")
        if "0" * 40 in (self.head_sha, self.comparison_sha, self.pr_base_sha):
            raise ValueError("Expected nonzero commit SHA")
        return self


class SourceSide(Contract):
    sha: Sha
    value: EvidenceValue
    signature: EvidenceValue | None = None
    start_line: Annotated[int, Field(strict=True, ge=1, le=1_000_000)] | None = None
    end_line: Annotated[int, Field(strict=True, ge=1, le=1_000_000)] | None = None

    @model_validator(mode="after")
    def validate_range(self):
        if (self.start_line is None) != (self.end_line is None):
            raise ValueError("A source range needs both endpoints")
        if self.start_line is not None and self.start_line > self.end_line:
            raise ValueError("Invalid source range")
        return self


class SupportLocator(Contract):
    path: Annotated[str, Field(min_length=1, max_length=256)]
    symbol: Annotated[str, Field(min_length=1, max_length=256)]
    sha: Sha
    start_line: Annotated[int, Field(strict=True, ge=1, le=1_000_000)]
    end_line: Annotated[int, Field(strict=True, ge=1, le=1_000_000)]


class SourceFact(Contract):
    evidence_id: Ref
    path: Annotated[str, Field(min_length=1, max_length=256)]
    symbol: Annotated[str, Field(min_length=1, max_length=256)]
    facet: Literal["METHOD_SIGNATURE", "API_ROUTE", "HTTP_METHOD", "LITERAL_VALUE", "BEHAVIOR"]
    supports: Annotated[list[SupportLocator], Field(max_length=3)] = Field(default_factory=list)

    @model_serializer(mode="wrap")
    def wire(self, handler):
        # Preserve canonical request fingerprints for pre-chain idempotent replays.
        result = handler(self)
        if not self.supports:
            result.pop("supports", None)
        return result

    before: SourceSide | None = None
    after: SourceSide | None = None

    @model_validator(mode="after")
    def validate_sides(self):
        if self.before is None and self.after is None:
            raise ValueError("At least one deterministic source fact is required")
        return self


class Candidate(Target):
    candidate_id: Ref
    section_path: Section
    binding_id: Ref
    claim_id: Ref
    document_bound_sha: Sha
    source_facts: Annotated[list[SourceFact], Field(min_length=1, max_length=8)]

    @model_validator(mode="after")
    def unique_facts(self):
        if len({fact.evidence_id for fact in self.source_facts}) != len(self.source_facts):
            raise ValueError("Evidence IDs must be unique within a candidate")
        return self


class ExecutionRequest(Contract):
    scope: Scope
    execution_id: UUID
    job_id: UUID
    attempt_id: Ref
    task_kind: TaskKind
    deadline_at: AwareDatetime
    provider_attempt_budget: Annotated[int, Field(strict=True, ge=1, le=4)]
    source_binding: SourceBinding
    candidates: Annotated[list[Candidate], Field(min_length=1, max_length=4)]

    @model_validator(mode="after")
    def exact_sources(self):
        self.deadline_at = self.deadline_at.astimezone(timezone.utc)
        if self.execution_id.int == 0 or self.job_id.int == 0:
            raise ValueError("Expected non-nil execution and job IDs")
        if len({item.candidate_id for item in self.candidates}) != len(self.candidates):
            raise ValueError("Candidate IDs must be unique")
        versions = {}
        for item in self.candidates:
            if versions.setdefault(item.document_id, item.document_version_id) != item.document_version_id:
                raise ValueError("A single Published version is permitted per document")
            for fact in item.source_facts:
                if any(s.sha != self.source_binding.head_sha or s.end_line < s.start_line for s in fact.supports):
                    raise ValueError("Invalid supporting locator")
                if fact.before is not None and fact.before.sha != self.source_binding.comparison_sha:
                    raise ValueError("Before evidence must reference comparison SHA")
                if fact.after is not None and fact.after.sha != self.source_binding.head_sha:
                    raise ValueError("After evidence must reference target head SHA")
        return self


class Cancellation(Contract):
    reason: Literal["CALLER_CANCELLED", "SOURCE_SUPERSEDED", "CALLER_DEADLINE"]


class ExecutionView(Contract):
    execution_id: UUID
    job_id: UUID
    attempt_id: Ref
    task_kind: TaskKind
    status: ExecutionState
    attempts: int
    deadline_at: AwareDatetime
    created_at: AwareDatetime
    started_at: AwareDatetime | None
    updated_at: AwareDatetime
    finished_at: AwareDatetime | None
    reason_code: str | None
    correlation_id: UUID


class GroundedEdit(Contract):
    """Reference a server-pinned quote and its immutable source evidence group."""
    quote_ref: Annotated[int, Field(strict=True, ge=1, le=32)]
    replacement_markdown: Annotated[str, Field(min_length=1, max_length=400)]


class ChainDecision(Contract):
    grounded_edits: Annotated[list[GroundedEdit], Field(max_length=8)]
    verdict: Literal["BEHAVIOR_MISMATCH", "INCONCLUSIVE"]
    model_confidence: UnitScore


class ModelClaim(Contract):
    fact_ref: Annotated[int, Field(strict=True, ge=1, le=8)]
    context_ref: Annotated[int, Field(strict=True, ge=1, le=8)]
    observed_value: EvidenceValue
    document_quote: EvidenceValue


class ModelAssessment(Contract):
    candidate_ref: Annotated[int, Field(strict=True, ge=1, le=4)]
    verdict: Verdict
    rationale: Annotated[str, Field(min_length=1, max_length=600)]
    claims: Annotated[list[ModelClaim], Field(max_length=8)]
    model_confidence: UnitScore | None = None
    replacement_markdown: Annotated[str, Field(min_length=1, max_length=1500)] | None = None


class ModelOutput(Contract):
    assessments: Annotated[list[ModelAssessment], Field(min_length=1, max_length=4)]


class Citation(Contract):
    chunk_id: UUID
    document_id: UUID
    document_version_id: UUID
    content_revision_id: UUID
    source_sha: Sha
    content_hash: Annotated[str, Field(pattern=r"^[0-9a-f]{64}$")]
    snapshot_fingerprint: Annotated[str, Field(pattern=r"^[0-9a-f]{64}$")]
    section_path: Section
    chunk_ordinal: int
    embedding_model_version: str
    similarity: UnitScore | None


class GroundedClaim(Contract):
    evidence_id: Ref
    chunk_id: UUID
    observed_value: EvidenceValue
    document_quote: EvidenceValue


class Confidence(Contract):
    score: UnitScore | None
    band: Literal["HIGH", "MEDIUM", "LOW", "NOT_EVALUATED"]
    policy_version: str
    grounding_match: UnitScore | None
    semantic_similarity: UnitScore | None
    model_self_score: UnitScore | None
    reason_codes: list[str]


class BehavioralEdit(Contract):
    document_quote: EvidenceValue
    replacement: Annotated[str, Field(min_length=1, max_length=400)]
    evidence_ids: Annotated[list[Ref], Field(min_length=1, max_length=8)]


class SectionReplacement(Contract):
    behavioral_edits: Annotated[list[BehavioralEdit], Field(min_length=1, max_length=8)] | None = None
    operation: Literal["REPLACE_SECTION"] = "REPLACE_SECTION"
    base_document_version_id: UUID
    base_content_revision_id: UUID
    base_content_hash: str
    section_path: Section
    base_chunk_id: UUID
    base_chunk_ordinal: int
    base_section_sha256: str
    replacement_markdown: str


class Assessment(Contract):
    candidate_id: Ref
    document_id: UUID
    document_version_id: UUID
    document_bound_sha: Sha
    binding_id: Ref
    claim_id: Ref
    section_path: Section
    verdict: Verdict
    reason_code: str | None = None
    rationale: str | None = None
    grounded_claims: list[GroundedClaim]
    source_facts: list[SourceFact]
    context_refs: list[Citation]
    confidence: Confidence
    suggestion: SectionReplacement | None = None


class PublishedStamp(Target):
    content_revision_id: UUID | None
    snapshot_fingerprint: str | None
    source_sha: Sha | None


class ProviderTiming(Contract):
    total_ms: int | None = None
    load_ms: int | None = None
    prompt_eval_ms: int | None = None
    generation_ms: int | None = None
    prompt_tokens: int | None = None
    generated_tokens: int | None = None


class ExecutionResult(Contract):
    execution_id: UUID
    job_id: UUID
    attempt_id: Ref
    task_kind: TaskKind
    scope: Scope
    source_binding: SourceBinding
    outcome: Literal["ASSESSED", "INCONCLUSIVE"]
    assessments: list[Assessment]
    published_targets: list[PublishedStamp]
    provider: Literal["OLLAMA_LOCAL"] = "OLLAMA_LOCAL"
    model: str
    model_digest: str
    prompt_version: str
    schema_version: str
    data_policy_version: str
    chunking_version: str
    embedding_model_version: str
    provider_duration_ms: int | None = None
    provider_timing: ProviderTiming | None = None
    completed_at: datetime
