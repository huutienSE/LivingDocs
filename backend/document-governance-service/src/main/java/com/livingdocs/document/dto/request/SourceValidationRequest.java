package com.livingdocs.document.dto.request;

import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Getter;

/** API-070 wire body, built exclusively from S04 persisted provenance. */
@Getter
@AllArgsConstructor
public class SourceValidationRequest {
    private final UUID repositoryConnectionId;
    private final String targetKind;
    private final String targetRef;
    private final String boundHeadSha;
    private final String configRevision;
}
