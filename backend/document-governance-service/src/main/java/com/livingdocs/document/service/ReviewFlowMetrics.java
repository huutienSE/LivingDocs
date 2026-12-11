package com.livingdocs.document.service;

import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.ReviewStage;
import com.livingdocs.document.model.ManagerDecisionAction;
import com.livingdocs.document.model.ReviewAction;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * LIV-135 Business Flow: dem quyet dinh Staff Review va Manager Decision.
 * Counter chi tang sau khi transaction ghi quyet dinh commit thanh cong; rollback hoac replay
 * idempotent khong tang. Nhan chi la enum (stage, decision, from_state, to_state), khong co ID.
 */
@Component
public class ReviewFlowMetrics {
    static final String METRIC = "livingdocs.review.decisions";

    private final MeterRegistry registry;

    public ReviewFlowMetrics(MeterRegistry registry) {
        this.registry = registry;
        // Dang ky san series = 0 cho cac chuyen trang thai hop le, de increase()/rate() tinh ca lan dau
        // sau khi service khoi dong. Dich den lay tu chinh DocumentVersion.reviewed()/decided().
        DocumentVersion inStaffReview = new DocumentVersion(null, null, null, null, null, null,
                DocumentState.IN_REVIEW, ReviewStage.STAFF_REVIEW, 0);
        DocumentVersion inManagerApproval = new DocumentVersion(null, null, null, null, null, null,
                DocumentState.IN_REVIEW, ReviewStage.MANAGER_APPROVAL, 0);
        for (ReviewAction action : ReviewAction.values()) {
            counter("staff", action.name(), DocumentState.IN_REVIEW, inStaffReview.reviewed(action).state());
        }
        for (ManagerDecisionAction action : ManagerDecisionAction.values()) {
            counter("manager", action.name(), DocumentState.IN_REVIEW, inManagerApproval.decided(action).state());
        }
    }

    public void staffDecisionRecorded(ReviewAction decision, DocumentState from, DocumentState to) {
        afterCommit(counter("staff", decision.name(), from, to));
    }

    public void managerDecisionRecorded(ManagerDecisionAction decision, DocumentState from, DocumentState to) {
        afterCommit(counter("manager", decision.name(), from, to));
    }

    private Counter counter(String stage, String decision, DocumentState from, DocumentState to) {
        return Counter.builder(METRIC)
                .description("Review decisions committed, by stage and state transition")
                .tag("stage", stage)
                .tag("decision", decision)
                .tag("from_state", from.name())
                .tag("to_state", to.name())
                .register(registry);
    }

    private static void afterCommit(Counter counter) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            // Goi ngoai transaction la loi lap trinh: khong dem de tranh so lieu sai.
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                counter.increment();
            }
        });
    }
}
