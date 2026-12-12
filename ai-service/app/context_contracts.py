"""Wire contracts shared by admission, worker and retrieval."""
from datetime import datetime
from enum import StrEnum
from typing import Annotated, Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, model_validator
from pydantic.alias_generators import to_camel


class Contract(BaseModel):
    model_config = ConfigDict(alias_generator=to_camel, populate_by_name=True, extra="forbid")


class Scope(Contract):
    tenant_id: UUID
    workspace_id: UUID
    repository_connection_id: UUID

    def keys(self):
        return (self.tenant_id, self.workspace_id, self.repository_connection_id)


class Target(Contract):
    document_id: UUID
    document_version_id: UUID


class IndexSyncRequest(Contract):
    scope: Scope
    document_id: UUID
    expected_document_version_id: UUID | None = None


class ScopedRetrievalRequest(Contract):
    scope: Scope
    targets: Annotated[list[Target], Field(min_length=1, max_length=10)]
    query_text: Annotated[str, Field(min_length=1, max_length=4096)]
    top_k: Annotated[int, Field(strict=True, ge=1, le=10)] = 5

    @model_validator(mode="after")
    def valid_selection(self):
        if len({target.document_id for target in self.targets}) != len(self.targets):
            raise ValueError("Document targets must be unique")
        if not self.query_text.strip():
            raise ValueError("Query text is required")
        return self


class Snapshot(Contract):
    document_id: UUID
    eligibility: Literal["INDEXABLE", "NOT_INDEXABLE"]
    document_version_id: UUID | None = None
    version_no: int | None = None
    version_revision: int | None = None
    content_revision_id: UUID | None = None
    content_hash: str | None = None
    hash_algorithm: str | None = None
    source_sha: str | None = None
    source_target_kind: str | None = None
    source_target_ref: str | None = None
    source_config_revision: str | None = None
    format: Literal["MARKDOWN", "TEXT"] | None = None
    snapshot_fingerprint: str | None = None
    text: str | None = None
    reason_code: str | None = None

    @model_validator(mode="after")
    def valid_snapshot(self):
        if self.eligibility == "INDEXABLE":
            required = (self.document_version_id, self.content_revision_id, self.content_hash, self.hash_algorithm,
                        self.source_sha, self.source_target_kind, self.source_target_ref, self.source_config_revision,
                        self.format, self.snapshot_fingerprint)
            if (not all(required) or self.version_no is None or self.version_no < 1
                    or self.version_revision is None or self.version_revision < 0):
                raise ValueError("Missing authoritative snapshot metadata")
        elif not self.reason_code or self.text is not None:
            raise ValueError("Invalid non-indexable context")
        return self

    def identity(self):
        return self.model_dump(mode="json", exclude={"text"})

    @property
    def indexable(self):
        return self.eligibility == "INDEXABLE"


class SyncStatus(StrEnum):
    QUEUED = "QUEUED"
    RUNNING = "RUNNING"
    INDEXED = "INDEXED"
    REMOVED = "REMOVED"
    STALE = "STALE"
    BLOCKED = "BLOCKED"
    FAILED = "FAILED"

    @property
    def pending(self):
        return self in (SyncStatus.QUEUED, SyncStatus.RUNNING)


class SyncReceipt(Contract):
    sync_id: UUID
    status: SyncStatus
    document_id: UUID
    document_version_id: UUID | None = None
    content_revision_id: UUID | None = None
    snapshot_fingerprint: str | None = None
    created_at: datetime
    updated_at: datetime
    reason_code: str | None = None


class ContextRef(Contract):
    chunk_id: UUID
    document_id: UUID
    document_version_id: UUID
    content_revision_id: UUID
    source_sha: str
    content_hash: str
    section_path: list[str]
    chunk_ordinal: int
    embedding_model_version: str
    text: str
    distance: float


class Coverage(Contract):
    document_id: UUID
    document_version_id: UUID
    status: Literal["INDEXED", "NOT_INDEXED", "NO_ELIGIBLE_CONTEXT"]


class ScopedRetrievalResult(Contract):
    outcome: Literal["MATCHED", "PARTIAL", "NO_CONTEXT"]
    context_refs: list[ContextRef]
    coverage: list[Coverage]


class Problem(Contract):
    type: str
    title: str
    status: int
    detail: str
    instance: str
    code: str
    correlation_id: str


class ContextFailure(Exception):
    def __init__(self, status: int, code: str, detail: str = ""):
        super().__init__(code)
        self.status = status
        self.code = code
        self.detail = detail
