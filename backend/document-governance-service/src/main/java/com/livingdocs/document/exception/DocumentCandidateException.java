package com.livingdocs.document.exception;

/** Candidate-specific validation, authorization, and state conflicts use the existing review Problem handler. */
public final class DocumentCandidateException extends ReviewException {
    public DocumentCandidateException(ReviewErrorCode code, String message) {
        super(code, message);
    }
}
