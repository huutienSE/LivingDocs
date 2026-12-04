package com.livingdocs.document.exception;

public final class DocumentDraftException extends ReviewException {
    public DocumentDraftException(ReviewErrorCode code, String message) {
        super(code, message);
    }

    public static DocumentDraftException sourceUnavailable() {
        return new DocumentDraftException(ReviewErrorCode.SOURCE_RESOLVE_UNAVAILABLE,
                "The current source could not be verified.");
    }

    public static DocumentDraftException staleSha() {
        return new DocumentDraftException(ReviewErrorCode.STALE_SHA,
                "The source head differs from the requested SHA.");
    }
}
