package com.livingdocs.document.model;

import com.livingdocs.document.exception.ApprovalTransitionForbiddenException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import org.springframework.stereotype.Component;

/** State machine for Manager decisions. Staff PASS is implied by the MANAGER_APPROVAL stage. */
@Component
public class ManagerTransitionPolicy {

    /** Target state of a decision; the persisted CHECK constraint requires stage NULL outside IN_REVIEW. */
    public record Target(DocumentState state, ReviewStage stage) {}

    public void requireDecidable(DocumentVersion version, ManagerDecisionCommand command) {
        if (version.state() != DocumentState.IN_REVIEW || version.reviewStage() != ReviewStage.MANAGER_APPROVAL) {
            throw new ApprovalTransitionForbiddenException();
        }
        if (command.decision().requiresReason() && command.reason() == null) {
            throw new ReviewRequestException(ReviewErrorCode.RETURN_REASON_REQUIRED,
                    "A reason is required for " + command.decision().name() + ".");
        }
    }

    public Target target(ManagerDecision decision) {
        return switch (decision) {
            case FINAL_APPROVE -> new Target(DocumentState.APPROVED, null);
            // Returning to Staff reopens Staff Review, so a new Staff PASS is required before Manager approval.
            case RETURN_TO_STAFF -> new Target(DocumentState.IN_REVIEW, ReviewStage.STAFF_REVIEW);
            case RETURN_TO_DEVELOPER -> new Target(DocumentState.DRAFT, null);
            case REJECT -> new Target(DocumentState.REJECTED, null);
        };
    }
}
