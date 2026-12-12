package com.livingdocs.document.exception;

public final class RevalidationException extends ReviewException {
    private RevalidationException(ReviewErrorCode code, String message) {
        super(code, message);
    }

    public static RevalidationException invalidCheckpoint() {
        return new RevalidationException(ReviewErrorCode.STATE_TRANSITION_FORBIDDEN,
                "Revalidation requires a stale version with an intact workflow checkpoint.");
    }

    public static RevalidationException forbidden() {
        return new RevalidationException(ReviewErrorCode.REVIEW_FORBIDDEN,
                "Permission for the prior workflow checkpoint is required.");
    }
}
