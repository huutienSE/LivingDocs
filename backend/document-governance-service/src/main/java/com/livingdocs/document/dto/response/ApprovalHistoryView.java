package com.livingdocs.document.dto.response;

import com.livingdocs.document.entity.ApprovalDecisionEntity;
import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.ManagerDecision;
import com.livingdocs.document.model.ReviewStage;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;

/** ApprovalHistoryView (API-125): one page of Manager decisions for a version, newest first. */
@Schema(name = "ApprovalHistoryView", additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record ApprovalHistoryView(UUID versionId, long revision, int page, int size, long totalElements,
                                  int totalPages, List<Item> items) {

    public static ApprovalHistoryView of(UUID versionId, long revision, Page<ApprovalDecisionEntity> result) {
        return new ApprovalHistoryView(versionId, revision, result.getNumber(), result.getSize(),
                result.getTotalElements(), result.getTotalPages(),
                result.getContent().stream().map(Item::from).toList());
    }

    public record Item(UUID decisionId, ManagerDecision decision, String reason, String sourceEvidenceRef,
                       UUID approverIdentityId, Instant decidedAt, int roundNo,
                       DocumentState fromState, ReviewStage fromReviewStage,
                       DocumentState resultingState, ReviewStage resultingReviewStage, Long resultingRevision) {

        static Item from(ApprovalDecisionEntity e) {
            return new Item(e.getId(), e.getDecision(), e.getReason(), e.getSourceEvidenceRef(),
                    e.getApproverId(), e.getDecidedAt(), e.getRoundNo(), e.getFromState(), e.getFromStage(),
                    e.getResultingState(), e.getResultingStage(), e.getResultingRevision());
        }
    }
}
