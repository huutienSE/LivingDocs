package com.livingdocs.document.exception;

public final class PublishException extends ReviewException {
    public PublishException(ReviewErrorCode code, String message) {
        super(code, message);
    }
}
