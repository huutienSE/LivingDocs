package com.livingdocs.document.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/** API-126 body: the Manager identity that takes over final approval of the version. */
public record ApprovalAssignmentRequest(
        @NotNull UUID assigneeIdentityId,
        @Size(max = 1000) String reason) {
}
