package com.livingdocs.document.dto.response;

import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** S02-owned evidence; never accepted from the public Staff Decision body. */
@Getter
@Setter
@NoArgsConstructor
public class SourceValidationReceipt {
    private String validationStatus;
    private String reason;
    private UUID validationId;
    private UUID tenantId;
    private UUID workspaceId;
    private UUID repositoryConnectionId;
    private String targetKind;
    private String targetRef;
    private String validatedHeadSha;
    private String configRevision;
    private String sourceRevision;
    private Boolean eventAuthorityVerified;
    private Instant checkedAt;
    private Instant expiresAt;
}
