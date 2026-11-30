package com.livingdocs.document.exception;

public final class InsufficientApprovalScopeException extends ReviewException {
    public InsufficientApprovalScopeException() {
        super(ReviewErrorCode.FORBIDDEN_SCOPE, "Manager approval access to this resource is required.");
    }
}
