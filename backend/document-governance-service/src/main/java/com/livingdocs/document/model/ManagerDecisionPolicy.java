package com.livingdocs.document.model;

import com.livingdocs.document.exception.ManagerDecisionException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.exception.SourceEvidenceInsufficientException;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
public class ManagerDecisionPolicy {
    public void requireManagerDecision(DocumentVersion version, ManagerDecisionAction action,
                                       String reason, List<UUID> evidenceRefs) {
        if (version.state() != DocumentState.IN_REVIEW || version.reviewStage() != ReviewStage.MANAGER_APPROVAL) {
            throw ManagerDecisionException.invalidState();
        }
        if (action == null) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "A manager decision is required.");
        }
        if (action != ManagerDecisionAction.FINAL_APPROVE && (reason == null || reason.isBlank())) {
            throw ManagerDecisionException.reasonRequired();
        }
        if (action == ManagerDecisionAction.FINAL_APPROVE
                && version.repositoryConnectionId() != null
                && (version.sourceSha() == null || version.sourceSha().isBlank())) {
            throw new SourceEvidenceInsufficientException();
        }
    }
}
