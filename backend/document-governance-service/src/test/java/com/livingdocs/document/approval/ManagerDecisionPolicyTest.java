package com.livingdocs.document.approval;

import com.livingdocs.document.exception.ManagerDecisionException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.exception.SourceEvidenceInsufficientException;
import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.ManagerDecisionAction;
import com.livingdocs.document.model.ManagerDecisionPolicy;
import com.livingdocs.document.model.ReviewStage;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ManagerDecisionPolicyTest {
    private final ManagerDecisionPolicy policy = new ManagerDecisionPolicy();

    private DocumentVersion version(DocumentState state, ReviewStage stage, UUID repoId, String sourceSha) {
        UUID id = UUID.randomUUID();
        return new DocumentVersion(id, id, id, id, repoId, sourceSha, state, stage, 3);
    }

    @Test
    void allowsAllFourD1DecisionsInManagerApprovalWithValidPreconditions() {
        var ready = version(DocumentState.IN_REVIEW, ReviewStage.MANAGER_APPROVAL, UUID.randomUUID(), "a".repeat(40));

        assertThatCode(() -> policy.requireManagerDecision(ready, ManagerDecisionAction.FINAL_APPROVE, null, List.of()))
                .doesNotThrowAnyException();
        assertThatCode(() -> policy.requireManagerDecision(ready, ManagerDecisionAction.FINAL_APPROVE, "LGTM", List.of(UUID.randomUUID())))
                .doesNotThrowAnyException();
        assertThatCode(() -> policy.requireManagerDecision(ready, ManagerDecisionAction.RETURN_TO_STAFF, "Check citations", List.of()))
                .doesNotThrowAnyException();
        assertThatCode(() -> policy.requireManagerDecision(ready, ManagerDecisionAction.RETURN_TO_DEVELOPER, "Rewrite section 2", List.of()))
                .doesNotThrowAnyException();
        assertThatCode(() -> policy.requireManagerDecision(ready, ManagerDecisionAction.REJECT, "Duplicate proposal", List.of()))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsEveryStateOutsideInReviewManagerApproval() {
        List<DocumentVersion> invalidStates = List.of(
                version(DocumentState.DRAFT, null, UUID.randomUUID(), "a".repeat(40)),
                version(DocumentState.IN_REVIEW, ReviewStage.STAFF_REVIEW, UUID.randomUUID(), "a".repeat(40)),
                version(DocumentState.IN_REVIEW, null, UUID.randomUUID(), "a".repeat(40)),
                version(DocumentState.APPROVED, null, UUID.randomUUID(), "a".repeat(40)),
                version(DocumentState.REJECTED, null, UUID.randomUUID(), "a".repeat(40)),
                version(DocumentState.PUBLISHED, null, UUID.randomUUID(), "a".repeat(40)),
                version(DocumentState.NEEDS_REVALIDATION, null, UUID.randomUUID(), "a".repeat(40)),
                version(DocumentState.SUPERSEDED, null, UUID.randomUUID(), "a".repeat(40)));

        for (var v : invalidStates) {
            for (var action : ManagerDecisionAction.values()) {
                assertThatThrownBy(() -> policy.requireManagerDecision(v, action, "reason", List.of()))
                        .isInstanceOf(ManagerDecisionException.class)
                        .extracting(e -> ((ManagerDecisionException) e).getErrorCode())
                        .isEqualTo(ReviewErrorCode.STATE_TRANSITION_FORBIDDEN);
            }
        }
    }

    @Test
    void requiresNonNullDecisionAndNonBlankReasonForReturnAndReject() {
        var ready = version(DocumentState.IN_REVIEW, ReviewStage.MANAGER_APPROVAL, UUID.randomUUID(), "a".repeat(40));

        assertThatThrownBy(() -> policy.requireManagerDecision(ready, null, "reason", List.of()))
                .isInstanceOf(ReviewRequestException.class)
                .extracting(e -> ((ReviewRequestException) e).getErrorCode())
                .isEqualTo(ReviewErrorCode.INVALID_REQUEST);

        for (var action : List.of(ManagerDecisionAction.RETURN_TO_STAFF, ManagerDecisionAction.RETURN_TO_DEVELOPER, ManagerDecisionAction.REJECT)) {
            for (String blank : new String[]{null, "", "   \t\n"}) {
                assertThatThrownBy(() -> policy.requireManagerDecision(ready, action, blank, List.of()))
                        .isInstanceOf(ManagerDecisionException.class)
                        .extracting(e -> ((ManagerDecisionException) e).getErrorCode())
                        .isEqualTo(ReviewErrorCode.RETURN_REASON_REQUIRED);
            }
        }
    }

    @Test
    void finalApproveRequiresNonBlankSourceShaWhenRepositoryBoundWhileReturnsDoNot() {
        var missingSha = version(DocumentState.IN_REVIEW, ReviewStage.MANAGER_APPROVAL, UUID.randomUUID(), "   ");

        assertThatThrownBy(() -> policy.requireManagerDecision(missingSha, ManagerDecisionAction.FINAL_APPROVE, null, List.of()))
                .isInstanceOf(SourceEvidenceInsufficientException.class);

        assertThatCode(() -> policy.requireManagerDecision(missingSha, ManagerDecisionAction.RETURN_TO_STAFF, "Need source", List.of()))
                .doesNotThrowAnyException();
        assertThatCode(() -> policy.requireManagerDecision(missingSha, ManagerDecisionAction.RETURN_TO_DEVELOPER, "Need source", List.of()))
                .doesNotThrowAnyException();
        assertThatCode(() -> policy.requireManagerDecision(missingSha, ManagerDecisionAction.REJECT, "Invalid", List.of()))
                .doesNotThrowAnyException();
    }
}
