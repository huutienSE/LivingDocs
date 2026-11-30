package com.livingdocs.document;
import com.livingdocs.document.entity.ReviewCommentEntity;
import com.livingdocs.document.mapper.ReviewCommentsMapper;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import static org.assertj.core.api.Assertions.*;
class ReviewCommentsMapperTest {
    @Test void preservesOpaqueHistoricalReferenceAndNullableSectionWithoutInventingClassification() {
        var mapper=Mappers.getMapper(ReviewCommentsMapper.class);var id=UUID.randomUUID();var actor=UUID.randomUUID();var version=UUID.randomUUID();var time=Instant.now();
        for(String section:new String[]{null,"old:heading#1 / literal"}) {
            var item=mapper.toResponse(ReviewCommentEntity.builder().id(id).versionId(version).tenantId(UUID.randomUUID()).actorIdentityId(actor).sectionRef(section).message("Original feedback").createdAt(time).build());
            assertThat(item.getId()).isEqualTo(id);assertThat(item.getVersionId()).isEqualTo(version);assertThat(item.getActorIdentityId()).isEqualTo(actor);
            assertThat(item.getSectionRef()).isEqualTo(section);assertThat(item.getMessage()).isEqualTo("Original feedback");assertThat(item.getCreatedAt()).isEqualTo(time);
        }
    }
}
