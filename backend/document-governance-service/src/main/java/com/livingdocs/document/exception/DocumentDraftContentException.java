package com.livingdocs.document.exception;

public final class DocumentDraftContentException extends ReviewException {
    public DocumentDraftContentException(ReviewErrorCode code, String message) {
        super(code, message);
    }
}
