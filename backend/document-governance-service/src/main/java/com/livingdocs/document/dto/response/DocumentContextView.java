package com.livingdocs.document.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.UUID;

public record DocumentContextView(List<Item> items) {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Item(UUID documentId, Eligibility eligibility, UUID documentVersionId, Integer versionNo,
                       Long versionRevision, UUID contentRevisionId, String contentHash, String hashAlgorithm,
                       String sourceSha, String sourceTargetKind, String sourceTargetRef, String sourceConfigRevision,
                       String format, String snapshotFingerprint, String text, String reasonCode) {}
    public enum Eligibility { INDEXABLE, NOT_INDEXABLE }
}
