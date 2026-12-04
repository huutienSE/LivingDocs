package com.livingdocs.document.exception;

public final class DocumentReadException extends ReviewException {
    public DocumentReadException(ReviewErrorCode code, String message) {
        super(code, message);
    }
}
