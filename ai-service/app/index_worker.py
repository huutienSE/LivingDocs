"""S05 index synchronization worker, deployed separately from the REST process."""
import logging
import signal
import threading

from prometheus_client import Counter, Histogram, start_http_server
from psycopg import Error as DatabaseError
from psycopg_pool import PoolTimeout

from .context_contracts import ContextFailure, Snapshot, SyncStatus
from .data_gate import content_chunks
from .main import create_runtime
from .workload_auth import Authority

LOG = logging.getLogger(__name__)
OUTCOMES = Counter("livingdocs_s05_index_worker_outcomes_total", "Index worker outcomes", ["outcome"])
DURATION = Histogram("livingdocs_s05_index_worker_job_seconds", "Index worker processing duration")


class IndexWorker:
    def __init__(self, repo, clients):
        self.repo = repo
        self.clients = clients

    def process_one(self):
        claim = self.repo.claim()
        if not claim:
            return False
        scope, job = claim
        with DURATION.time():
            try:
                self.execute(scope, job)
            except ContextFailure as failure:
                if failure.code == "INDEX_CLAIM_EXPIRED":
                    return True
                transient = (failure.status in (429, 503) and
                             failure.code not in {"EMBEDDING_MODEL_MISMATCH", "EMBEDDING_INVALID_RESULT"})
                if transient and job["attempts"] < 4:
                    status, delay = SyncStatus.QUEUED, 2 ** job["attempts"]
                elif failure.status in (403, 404, 409):
                    status, delay = SyncStatus.STALE, 0
                elif failure.status in (413, 422):
                    status, delay = SyncStatus.BLOCKED, 0
                else:
                    status, delay = SyncStatus.FAILED, 0
                self.repo.finish(scope, job, status, failure.code, delay)
                OUTCOMES.labels(status.value.lower()).inc()
                LOG.info("Index sync %s status=%s reason=%s", job["sync_id"], status, failure.code)
        return True

    def execute(self, scope, job):
        stamp = Authority(job["binding_revision"], job["authz_revision"])
        pinned = Snapshot.model_validate(job["snapshot"])
        snapshot, = self.clients.snapshots(scope, [pinned.document_id], stamp,
                                           pinned.document_version_id if pinned.indexable else None)
        if pinned.identity() != snapshot.identity():
            raise ContextFailure(409, "PUBLISHED_SNAPSHOT_CHANGED")
        chunks = content_chunks(snapshot) if snapshot.indexable else []
        def recheck_before_embedding():
            current, = self.clients.snapshots(scope, [pinned.document_id], stamp)
            if pinned.identity() != current.identity():
                raise ContextFailure(409, "PUBLISHED_SNAPSHOT_CHANGED")

        vectors = self.clients.embed([chunk.text for chunk in chunks], recheck_before_embedding) if chunks else []
        fresh, = self.clients.snapshots(scope, [pinned.document_id], stamp)
        if pinned.identity() != fresh.identity():
            raise ContextFailure(409, "PUBLISHED_SNAPSHOT_CHANGED")
        committed = self.repo.publish(scope, job, pinned, self.clients.model_version, chunks, vectors)
        outcome = "stale" if not committed else "indexed" if pinned.indexable else "removed"
        OUTCOMES.labels(outcome).inc()
        LOG.info("Index sync %s outcome=%s", job["sync_id"], outcome)


def main():
    logging.basicConfig(level=logging.INFO)
    stop = threading.Event()
    signal.signal(signal.SIGTERM, lambda *_: stop.set())
    signal.signal(signal.SIGINT, lambda *_: stop.set())
    runtime = create_runtime("ld_s05_index_worker")
    start_http_server(8001, addr="0.0.0.0")
    worker = IndexWorker(runtime.repository, runtime.clients)
    try:
        while not stop.is_set():
            try:
                if not worker.process_one():
                    stop.wait(1)
            except (DatabaseError, PoolTimeout):
                LOG.warning("Index worker database operation unavailable")
                OUTCOMES.labels("database_unavailable").inc()
                stop.wait(2)
    finally:
        runtime.close()


if __name__ == "__main__":
    main()
