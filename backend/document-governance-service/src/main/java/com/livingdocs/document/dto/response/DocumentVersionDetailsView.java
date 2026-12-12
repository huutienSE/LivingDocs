package com.livingdocs.document.dto.response;

import java.time.Instant;
import java.util.UUID;
import com.livingdocs.document.model.*;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.*;

@Getter @Setter @NoArgsConstructor
public class DocumentVersionDetailsView {
    private UUID versionId;
    private UUID documentId;
    private int versionNo;
    private DocumentState state;
    @Schema(nullable = true) private ReviewStage reviewStage;
    private long revision;
    private String creatorActorRef;
    @Schema(nullable = true) private UUID initiatedByIdentityId;
    private Instant createdAt;
    @Schema(nullable = true) private UUID templateVersionId;
    @Schema(nullable = true) private String sourceSha;
    @Schema(nullable = true) private String sourceTargetKind;
    @Schema(nullable = true) private String sourceTargetRef;
    @Schema(nullable = true) private String sourceComparisonSha;
    @Schema(nullable = true) private String sourceConfigRevision;
    @Schema(nullable = true) private Instant sourceCapturedAt;
    @Schema(nullable = true) private String content;
    @Schema(nullable = true) private ContentFormat contentFormat;
    @Schema(nullable = true) private String contentRef;
    @Schema(nullable = true) private Integer contentRevisionNo;
    @Schema(nullable = true) private UUID editorIdentityId;
    @Schema(nullable = true) private Instant contentCreatedAt;
    private ContentOrigin versionOrigin;
    @Schema(nullable = true) private ContentProvenanceView contentProvenance;
}
