"""Scoped admission and freshness-gated semantic retrieval."""
import hashlib
import json

from prometheus_client import Counter

from .context_contracts import ContextFailure, Coverage, ScopedRetrievalResult
from .data_gate import allowed_text

RETRIEVAL_OUTCOMES = Counter("livingdocs_s05_context_retrieval_total", "Scoped context retrieval outcomes", ["outcome"])


class ContextService:
    def __init__(self, repository, clients, auth):
        self.repository = repository
        self.clients = clients
        self.auth = auth

    def sync(self, request, key, authority):
        fingerprint = hashlib.sha256(json.dumps(
            request.model_dump(mode="json"), sort_keys=True, separators=(",", ":"),
        ).encode()).hexdigest()
        _, fresh = self.auth.current(request.scope)
        authority.require_current(fresh)
        replay = self.repository.receipt(request.scope, "workload:s03", key, fingerprint)
        if replay is not None:
            return replay
        snapshot, = self.clients.snapshots(request.scope, [request.document_id], authority)
        if request.expected_document_version_id and snapshot.document_version_id != request.expected_document_version_id:
            # A concurrent first admission may already have pinned the original snapshot.
            replay = self.repository.receipt(request.scope, "workload:s03", key, fingerprint)
            if replay is not None:
                return replay
            raise ContextFailure(409, "PUBLISHED_SNAPSHOT_CHANGED")
        _, fresh = self.auth.current(request.scope)
        authority.require_current(fresh)
        return self.repository.admit(request.scope, "workload:s03", key, fingerprint, snapshot, authority)

    def retrieve(self, request, authority):
        allowed_text(request.query_text, 4096)
        ids = [target.document_id for target in request.targets]
        snapshots = self.clients.snapshots(request.scope, ids, authority)
        for snapshot, target in zip(snapshots, request.targets, strict=True):
            if snapshot.document_version_id != target.document_version_id:
                raise ContextFailure(409, "PUBLISHED_SNAPSHOT_CHANGED")
        if any(snapshot.indexable for snapshot in snapshots):
            def recheck_authority():
                _, current = self.auth.current(request.scope)
                authority.require_current(current)

            vector, = self.clients.embed([request.query_text], recheck_authority)
            hits, indexed = self.repository.retrieve(request.scope, snapshots, authority.binding_revision,
                                                     self.clients.model_version, vector, request.top_k)
        else:
            hits, indexed = [], set()
        # Validate exact source metadata again before any cached fragment is released.
        rechecked = self.clients.snapshots(request.scope, ids, authority)
        if [snapshot.identity() for snapshot in snapshots] != [snapshot.identity() for snapshot in rechecked]:
            raise ContextFailure(409, "PUBLISHED_SNAPSHOT_CHANGED")
        chunks = []
        size = 0
        for hit in hits:
            allowed_text(hit.text, 2048)
            size += len(hit.text.encode("utf-8"))
            if size > 16384:
                break
            chunks.append(hit)
        coverage = [Coverage(document_id=snapshot.document_id, document_version_id=snapshot.document_version_id,
                             status=("INDEXED" if snapshot.document_id in indexed else
                                     "NOT_INDEXED" if snapshot.indexable else "NO_ELIGIBLE_CONTEXT"))
                    for snapshot in snapshots]
        outcome = "NO_CONTEXT" if not chunks else "MATCHED" if all(
            entry.status == "INDEXED" for entry in coverage) else "PARTIAL"
        RETRIEVAL_OUTCOMES.labels(outcome).inc()
        return ScopedRetrievalResult(outcome=outcome, context_refs=chunks, coverage=coverage)
