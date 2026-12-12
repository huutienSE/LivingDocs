package com.livingdocs.document.model;

public enum RevalidationStage {
    DRAFT(DocumentState.DRAFT, null, "DOCUMENT_AUTHOR"),
    STAFF_REVIEW(DocumentState.IN_REVIEW, ReviewStage.STAFF_REVIEW, "DOCUMENT_STAFF_REVIEW"),
    MANAGER_APPROVAL(DocumentState.IN_REVIEW, ReviewStage.MANAGER_APPROVAL, "DOCUMENT_FINAL_APPROVE"),
    APPROVED(DocumentState.APPROVED, null, "DOCUMENT_PUBLISH");

    public final DocumentState state;
    public final ReviewStage stage;
    public final String action;

    RevalidationStage(DocumentState state, ReviewStage stage, String action) {
        this.state = state;
        this.stage = stage;
        this.action = action;
    }
}
