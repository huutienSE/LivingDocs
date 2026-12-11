package com.livingdocs.document.dto.response;

import java.time.Instant;
import java.util.UUID;
import lombok.*;
import io.swagger.v3.oas.annotations.media.Schema;

@Getter @Setter @NoArgsConstructor
public class DocumentDetailsView {
    private UUID documentId;
    private UUID workspaceId;
    private UUID collectionId;
    @Schema(nullable = true) private UUID repositoryConnectionId;
    private String title;
    private String ownershipRef;
    private String status;
    private Instant createdAt;
    private Instant updatedAt;
    @Schema(nullable = true) private UUID latestVersionId;
}
