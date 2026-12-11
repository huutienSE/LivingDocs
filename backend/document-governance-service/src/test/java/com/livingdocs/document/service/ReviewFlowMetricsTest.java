package com.livingdocs.document.service;

import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.ManagerDecisionAction;
import com.livingdocs.document.model.ReviewAction;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReviewFlowMetricsTest {
    /** Transaction manager khong co tai nguyen: chi kich hoat synchronization commit/rollback that. */
    static final class NoOpTransactionManager extends AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) { }
        @Override protected void doCommit(DefaultTransactionStatus status) { }
        @Override protected void doRollback(DefaultTransactionStatus status) { }
    }

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ReviewFlowMetrics metrics = new ReviewFlowMetrics(registry);
    private final TransactionTemplate tx = new TransactionTemplate(new NoOpTransactionManager());

    private double count(String stage, String decision) {
        var counter = registry.find(ReviewFlowMetrics.METRIC).tag("stage", stage).tag("decision", decision).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void countsOnlyAfterCommit() {
        tx.executeWithoutResult(status -> {
            metrics.staffDecisionRecorded(ReviewAction.PASS, DocumentState.IN_REVIEW, DocumentState.IN_REVIEW);
            assertThat(count("staff", "PASS")).isZero();
        });
        tx.executeWithoutResult(status -> metrics.managerDecisionRecorded(
                ManagerDecisionAction.FINAL_APPROVE, DocumentState.IN_REVIEW, DocumentState.APPROVED));

        assertThat(count("staff", "PASS")).isEqualTo(1);
        assertThat(count("manager", "FINAL_APPROVE")).isEqualTo(1);
        assertThat(registry.find(ReviewFlowMetrics.METRIC).tag("to_state", "APPROVED").counter()).isNotNull();
    }

    @Test
    void rollbackDoesNotCount() {
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            metrics.staffDecisionRecorded(ReviewAction.RETURN_FOR_REVISION, DocumentState.IN_REVIEW, DocumentState.DRAFT);
            throw new IllegalStateException("audit insert failed");
        })).isInstanceOf(IllegalStateException.class);
        tx.executeWithoutResult(status -> {
            metrics.managerDecisionRecorded(ManagerDecisionAction.REJECT, DocumentState.IN_REVIEW, DocumentState.REJECTED);
            status.setRollbackOnly();
        });

        assertThat(count("staff", "RETURN_FOR_REVISION")).isZero();
        assertThat(count("manager", "REJECT")).isZero();
    }

    @Test
    void preRegistersRealTransitionsAtZero() {
        assertThat(registry.find(ReviewFlowMetrics.METRIC).counters()).hasSize(6)
                .allSatisfy(counter -> assertThat(counter.count()).isZero());
        assertThat(registry.find(ReviewFlowMetrics.METRIC).tag("stage", "manager").tag("decision", "FINAL_APPROVE")
                .tag("from_state", "IN_REVIEW").tag("to_state", "APPROVED").counter()).isNotNull();
        assertThat(registry.find(ReviewFlowMetrics.METRIC).tag("stage", "staff").tag("decision", "RETURN_FOR_REVISION")
                .tag("to_state", "DRAFT").counter()).isNotNull();
    }

    @Test
    void outsideTransactionDoesNotCount() {
        metrics.staffDecisionRecorded(ReviewAction.PASS, DocumentState.IN_REVIEW, DocumentState.IN_REVIEW);
        assertThat(count("staff", "PASS")).isZero();
    }
}
