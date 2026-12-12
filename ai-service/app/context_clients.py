"""Bounded S04 and Ollama transports; no provider retries in this layer."""
import math
import os
import re
from uuid import UUID

import httpx
from pydantic import ValidationError

from .context_contracts import ContextFailure, Scope, Snapshot
from .workload_auth import Authority, S04_CONTEXT, Transport, WorkloadAuth

DIMENSIONS = 1024
BATCH_SIZE = 16
MODEL = "bge-m3:latest"


class ContextClients:
    def __init__(self, transport: Transport, auth: WorkloadAuth):
        self.transport = transport
        self.auth = auth
        self.s04 = transport.trusted_url(os.environ["S05_S04_BASE_URL"]).rstrip("/")
        self.ollama = transport.trusted_url(os.environ["OLLAMA_BASE_URL"]).rstrip("/")
        self.digest = os.environ["S05_BGE_MODEL_DIGEST"].removeprefix("sha256:")
        if not re.fullmatch("[0-9a-f]{64}", self.digest):
            raise RuntimeError("Configure the full BGE model digest")
        self.model_version = f"{MODEL}@sha256:{self.digest}"

    def snapshots(self, scope: Scope, ids: list[UUID], stamp: Authority, version: UUID | None = None):
        token, fresh = self.auth.current(scope)
        stamp.require_current(fresh)
        body = {"scope": scope.model_dump(by_alias=True, mode="json"),
                "documentIds": list(map(str, ids)), "view": "CONTENT" if version else "METADATA"}
        if version:
            body["documentVersionId"] = str(version)
        try:
            response = self.transport.http.post(self.s04 + S04_CONTEXT, json=body,
                                                headers={"Authorization": f"Bearer {token}"})
            if response.status_code in (403, 404, 409):
                raise ContextFailure(response.status_code, {
                    403: "WORKLOAD_SCOPE_DENIED", 404: "DOCUMENT_NOT_FOUND", 409: "PUBLISHED_SNAPSHOT_CHANGED",
                }[response.status_code])
            if response.status_code != 200 or len(response.content) > 2 * 1024 * 1024:
                raise ContextFailure(503, "DOCUMENT_CONTEXT_UNAVAILABLE")
            items = [Snapshot.model_validate(item) for item in response.json()["data"]["items"]]
            if [item.document_id for item in items] != ids or (not version and any(item.text for item in items)):
                raise ContextFailure(503, "DOCUMENT_CONTEXT_UNAVAILABLE")
            if version and (items[0].document_version_id != version or items[0].indexable and not items[0].text):
                raise ContextFailure(409, "PUBLISHED_SNAPSHOT_CHANGED")
            return items
        except (httpx.HTTPError, KeyError, TypeError, ValueError, ValidationError) as error:
            raise ContextFailure(503, "DOCUMENT_CONTEXT_UNAVAILABLE") from error

    def check_model(self):
        try:
            response = self.transport.http.get(self.ollama + "/api/tags")
            response.raise_for_status()
            listing = response.json()["models"]
            if not any(row["name"] == MODEL and row["digest"].removeprefix("sha256:") == self.digest for row in listing):
                raise ContextFailure(503, "EMBEDDING_MODEL_MISMATCH")
        except (httpx.HTTPError, KeyError, TypeError, ValueError) as error:
            raise ContextFailure(503, "EMBEDDING_UNAVAILABLE") from error

    def embed(self, texts: list[str], recheck=None):
        self.check_model()
        output = []
        for start in range(0, len(texts), BATCH_SIZE):
            batch = texts[start:start + BATCH_SIZE]
            if recheck:
                recheck()
            try:
                response = self.transport.http.post(self.ollama + "/api/embed", timeout=25, json={
                    "model": MODEL, "input": batch, "truncate": False,
                })
                if response.status_code == 429:
                    raise ContextFailure(429, "EMBEDDING_RATE_LIMITED")
                response.raise_for_status()
                payload = response.json()
                vectors = payload["embeddings"]
                if payload["model"] not in {MODEL, "bge-m3"} or len(vectors) != len(batch):
                    raise ContextFailure(503, "EMBEDDING_INVALID_RESULT")
                for vector in vectors:
                    if (len(vector) != DIMENSIONS
                            or not all(type(value) in (int, float) and math.isfinite(value) for value in vector)
                            or not any(vector)):
                        raise ContextFailure(503, "EMBEDDING_INVALID_RESULT")
                output.extend(vectors)
            except (httpx.HTTPError, KeyError, TypeError, ValueError) as error:
                raise ContextFailure(503, "EMBEDDING_UNAVAILABLE") from error
        self.check_model()
        return output
