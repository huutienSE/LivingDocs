package com.livingdocs.document.exception;

/** Typed business rule failures for API-124 Manager decisions. */
public final class ManagerDecisionException extends ReviewException {
    private ManagerDecisionException(ReviewErrorCode code, String message) {
        super(code, message);
    }

    public static ManagerDecisionException invalidState() {
        return new ManagerDecisionException(ReviewErrorCode.STATE_TRANSITION_FORBIDDEN,
                "Version must be in Manager Approval.");
    }

    public static ManagerDecisionException reasonRequired() {
        return new ManagerDecisionException(ReviewErrorCode.RETURN_REASON_REQUIRED,
                "A non-blank reason is required for this manager decision.");
    }
}
