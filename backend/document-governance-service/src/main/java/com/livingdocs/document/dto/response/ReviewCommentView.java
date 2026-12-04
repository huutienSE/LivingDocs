package com.livingdocs.document.dto.response;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import lombok.Builder;
import lombok.Getter;
@Getter @Builder
@Schema(additionalProperties=Schema.AdditionalPropertiesValue.FALSE,
        requiredProperties={"id","versionId","actorIdentityId","sectionRef","message","createdAt"})
public class ReviewCommentView {
    private final UUID id;
    private final UUID versionId;
    private final UUID actorIdentityId;
    @Schema(nullable=true, maxLength=255, description="Opaque reference as recorded; may be null or outdated. GET does not validate or remap it against current content.")
    private final String sectionRef;
    private final String message;
    private final Instant createdAt;
}
