package com.livingdocs.document.exception;

public final class SourceChangedException extends ReviewException {
    private final boolean confirmedStaleSha;

    public SourceChangedException() {
        this(false);
    }

    public SourceChangedException(boolean confirmedStaleSha) {
        super(ReviewErrorCode.SOURCE_CHANGED_REVALIDATION_REQUIRED,
                "The bound source is no longer current. Revalidate before proceeding.");
        this.confirmedStaleSha = confirmedStaleSha;
    }

    public boolean confirmsStaleSha() {
        return confirmedStaleSha;
    }
}
