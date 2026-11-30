package com.livingdocs.document.exception;

public final class SelfApprovalForbiddenException extends ReviewException {
    public SelfApprovalForbiddenException() {
        super(ReviewErrorCode.SELF_APPROVAL_FORBIDDEN, "The approver created or edited this version.");
    }
}
