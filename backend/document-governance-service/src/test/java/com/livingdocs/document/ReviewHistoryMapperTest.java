package com.livingdocs.document;

import com.livingdocs.document.entity.ReviewHistoryEntry;
import com.livingdocs.document.mapper.ReviewHistoryMapper;
import com.livingdocs.document.model.*;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

class ReviewHistoryMapperTest {
    private final ReviewHistoryMapper mapper=Mappers.getMapper(ReviewHistoryMapper.class);
    private final JsonMapper json=new JsonMapper();
    @Test void preservesPersistedDecisionAndOnlyAllowlistedMetadata() {
        var row=ReviewHistoryEntry.builder().id("AUDIT:"+UUID.randomUUID()).origin(ReviewHistoryOrigin.AUDIT).actorRef("actor")
                .action("STAFF_REVIEW_RETURN_FOR_REVISION").occurredAt(Instant.now()).decision(ReviewAction.RETURN_FOR_REVISION)
                .feedback("Fix source").reviewRound(2).expectedRevision(7L).resultingRevision(8L)
                .metadataJson("{\"previousReviewStage\":\"STAFF_REVIEW\",\"previousRevision\":2,\"authorization\":{\"secret\":\"hidden\"}}") .build();
        var item=mapper.toResponse(row,json);assertThat(item.getPreviousRevision()).isEqualTo(7);assertThat(item.getNewRevision()).isEqualTo(8);
        assertThat(item.getPreviousReviewStage()).isEqualTo(ReviewStage.STAFF_REVIEW);assertThat(item.getReviewRound()).isEqualTo(2);
        assertThat(json.writeValueAsString(item)).doesNotContain("authorization","secret","metadataJson");
    }
    @Test void unknownOrInvalidLegacyMetadataStaysUnknown() {
        var row=ReviewHistoryEntry.builder().metadataJson("{\"previousReviewStage\":\"UNKNOWN\",\"newReviewStage\":5,\"previousRevision\":9223372036854775808,\"newRevision\":-1}").build();
        var item=mapper.toResponse(row,json);assertThat(item.getPreviousReviewStage()).isNull();assertThat(item.getNewReviewStage()).isNull();
        assertThat(item.getPreviousRevision()).isNull();assertThat(item.getNewRevision()).isNull();assertThat(mapper.revision(1.5)).isNull();
    }
}
