package com.livingdocs.document.mapper;

import com.livingdocs.document.dto.response.DocumentCreatedResponse;
import com.livingdocs.document.exception.DocumentCreationException;
import com.livingdocs.document.service.DocumentCreationSnapshotCodec;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Jackson 3 codec for API-100 durable response snapshots. */
@Component
@RequiredArgsConstructor
public class JacksonDocumentCreationSnapshotCodec implements DocumentCreationSnapshotCodec {
    private final JsonMapper json;

    @Override
    public String encode(DocumentCreatedResponse response) {
        try {
            return json.writeValueAsString(response);
        } catch (RuntimeException ex) {
            throw failure();
        }
    }

    @Override
    public DocumentCreatedResponse decode(String snapshotJson) {
        try {
            return json.readValue(snapshotJson, DocumentCreatedResponse.class);
        } catch (RuntimeException ex) {
            throw failure();
        }
    }

    private static DocumentCreationException failure() {
        return DocumentCreationException.persistenceError("Document creation receipt could not be processed.");
    }
}
