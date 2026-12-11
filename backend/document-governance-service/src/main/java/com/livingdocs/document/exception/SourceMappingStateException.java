package com.livingdocs.document.exception;

public final class SourceMappingStateException extends ReviewException {
    public SourceMappingStateException() {
        super(ReviewErrorCode.STATE_TRANSITION_FORBIDDEN, "Source mapping can only be assessed on a Draft version.");
    }
}
