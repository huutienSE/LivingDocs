package com.livingdocs.document.exception;

public final class ProvenanceIncompleteException extends ReviewException {
    public ProvenanceIncompleteException() {
        super(ReviewErrorCode.PROVENANCE_INCOMPLETE, "Content provenance or identity evidence is incomplete.");
    }
}
