package com.livingdocs.document.dto.response;

import java.util.UUID;

public record DocumentCandidateResponse(UUID operationId, UUID draftVersionId, UUID publishedVersionId,
                                        String confidenceBand, boolean needsAttention) {}
