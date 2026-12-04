package com.livingdocs.document;

import com.livingdocs.document.mapper.JacksonDocumentCreationSnapshotCodec;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;

class DocumentCreationSnapshotCodecTest {
    @Test
    void legacyRecordSnapshotRemainsReadableAndReencodesIdentically() {
        String snapshot = "{\"documentId\":\"11111111-1111-4111-8111-111111111111\","
                + "\"workspaceId\":\"22222222-2222-4222-8222-222222222222\","
                + "\"collectionId\":\"33333333-3333-4333-8333-333333333333\","
                + "\"repositoryConnectionId\":\"44444444-4444-4444-8444-444444444444\","
                + "\"title\":\"Legacy  title\","
                + "\"ownershipRef\":\"55555555-5555-4555-8555-555555555555\",\"status\":\"ACTIVE\"}";
        var codec = new JacksonDocumentCreationSnapshotCodec(new JsonMapper());

        var response = codec.decode(snapshot);

        assertThat(response.getDocumentId()).isEqualTo(UUID.fromString("11111111-1111-4111-8111-111111111111"));
        assertThat(codec.encode(response)).isEqualTo(snapshot);
    }
}
