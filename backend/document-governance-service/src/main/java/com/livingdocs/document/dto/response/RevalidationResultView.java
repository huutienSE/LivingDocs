package com.livingdocs.document.dto.response;

import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.RevalidationStage;
import com.livingdocs.document.model.ReviewStage;
import java.time.Instant;
import java.util.UUID;

import lombok.Value;

@Value
public class RevalidationResultView {
    UUID revalidationId;
    UUID documentVersionId;
    RevalidationStage priorStage;
    DocumentState resultingState;
    ReviewStage resultingReviewStage;
    String outcome;
    String evidenceStatus;
    String evaluatedHeadSha;
    long revision;
    Instant checkedAt;
}
