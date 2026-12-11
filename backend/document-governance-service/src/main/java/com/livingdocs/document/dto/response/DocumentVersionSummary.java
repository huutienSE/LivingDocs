package com.livingdocs.document.dto.response;

import java.time.Instant;
import java.util.UUID;
import com.livingdocs.document.model.*;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

@Getter @Setter @NoArgsConstructor
public class DocumentVersionSummary {
    private UUID versionId;
    private int versionNo;
    private DocumentState state;
    @Schema(nullable = true) private ReviewStage reviewStage;
    private long revision;
    private String creatorActorRef;
    private Instant createdAt;
}
