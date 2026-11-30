package com.livingdocs.document.exception;

public final class ApprovalTransitionForbiddenException extends ReviewException {
    public ApprovalTransitionForbiddenException() {
        super(ReviewErrorCode.STATE_TRANSITION_FORBIDDEN, "Version must be awaiting Manager approval.");
    }
}
