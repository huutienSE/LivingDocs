package com.livingdocs.document.service;

import com.livingdocs.document.dto.response.DocumentCreatedResponse;

/** Serializes and deserializes durable API-100 idempotency response snapshots. */
public interface DocumentCreationSnapshotCodec {
    String encode(DocumentCreatedResponse response);

    DocumentCreatedResponse decode(String snapshotJson);
}
