package com.livingdocs.document.model;

/** Manager outcomes (LD-API-001 API-124). Names match the approval_decisions CHECK constraint. */
public enum ManagerDecision {
    FINAL_APPROVE, RETURN_TO_STAFF, RETURN_TO_DEVELOPER, REJECT;

    /** RETURN_* and REJECT require a reason; FINAL_APPROVE does not. */
    public boolean requiresReason() {
        return this != FINAL_APPROVE;
    }

    /** Terminal and return outcomes are published to S03 through the outbox. */
    public boolean emitsLifecycleOutcome() {
        return this != FINAL_APPROVE;
    }
}
