package com.livingdocs.document.dto.response;

import java.util.UUID;

public record DocumentCandidateResponse(UUID operationId, UUID draftVersionId, UUID publishedVersionId,
                                        String confidenceBand, boolean needsAttention,
                                        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                                        PublicationProof correctivePublication) {
    public DocumentCandidateResponse(UUID operationId, UUID draftVersionId, UUID publishedVersionId,
                                     String confidenceBand, boolean needsAttention) {
        this(operationId, draftVersionId, publishedVersionId, confidenceBand, needsAttention, null);
    }

    public record PublicationProof(UUID documentId, UUID documentVersionId, UUID contentRevisionId, String headSha,
                                   String sectionHash, java.util.List<String> evidenceIds) {}
}
