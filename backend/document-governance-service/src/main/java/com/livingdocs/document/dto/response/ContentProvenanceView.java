package com.livingdocs.document.dto.response;

import com.livingdocs.document.model.ContentActorKind;
import com.livingdocs.document.model.ContentOrigin;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.Builder;
import lombok.Getter;

@Getter @Builder
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public class ContentProvenanceView {
    private final UUID revisionId;
    private final ContentOrigin origin;
    private final ContentActorKind actorKind;
    @Schema(nullable = true) private final String actorRef;
    @Schema(nullable = true) private final UUID initiatedByIdentityId;
    @Schema(nullable = true) private final UUID predecessorId;
    @Schema(nullable = true) private final String hashAlgorithm;
    @Schema(nullable = true) private final String contentHash;
    private final boolean provenanceVerified;
    private final boolean identityVerified;
    private final List<UUID> humanContributors;
    private final Map<String, String> evidence;
}
