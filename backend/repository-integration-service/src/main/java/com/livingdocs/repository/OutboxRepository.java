package com.livingdocs.repository;

import com.livingdocs.kafka.OutboxEventPublisher.OutboxRecord;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Invokes narrow SECURITY DEFINER outbox functions under short transactions
 * while preserving FORCE RLS on repository.repository_event_outbox.
 */
@Repository
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class OutboxRepository {
    private final EntityManager em;
    private final TransactionTemplate txTemplate;

    public OutboxRepository(EntityManager em, PlatformTransactionManager transactionManager) {
        this.em = Objects.requireNonNull(em, "em required");
        this.txTemplate = new TransactionTemplate(Objects.requireNonNull(transactionManager, "transactionManager required"));
    }

    public List<OutboxRecord> claim(String workerId, int batchSize, int leaseSeconds) {
        Objects.requireNonNull(workerId, "workerId required");
        return txTemplate.execute(status -> {
            constrainOutboxTx();
            @SuppressWarnings("unchecked")
            List<Object[]> rows = em.createNativeQuery("""
                    SELECT outbox_id, event_id, tenant_id, correlation_id, schema_version,
                           topic, partition_key, payload, attempt_count, max_attempts, lease_token
                    FROM repository.claim_repository_event_outbox(:workerId, :batchSize, :leaseSeconds)
                    """)
                    .setParameter("workerId", workerId)
                    .setParameter("batchSize", batchSize)
                    .setParameter("leaseSeconds", leaseSeconds)
                    .getResultList();
            return rows.stream()
                    .map(r -> new OutboxRecord(
                            (UUID) r[0],
                            (UUID) r[1],
                            (UUID) r[2],
                            (UUID) r[3],
                            ((Number) r[4]).intValue(),
                            (String) r[5],
                            (String) r[6],
                            (String) r[7],
                            ((Number) r[8]).intValue(),
                            ((Number) r[9]).intValue(),
                            (UUID) r[10]))
                    .toList();
        });
    }

    public boolean complete(UUID outboxId, UUID leaseToken, int kafkaPartition, long kafkaOffset) {
        Objects.requireNonNull(outboxId, "outboxId required");
        Objects.requireNonNull(leaseToken, "leaseToken required");
        Boolean completed = txTemplate.execute(status -> {
            constrainOutboxTx();
            Object result = em.createNativeQuery("""
                    SELECT repository.complete_repository_event_outbox(:outboxId, :leaseToken, :partition, :offset)
                    """)
                    .setParameter("outboxId", outboxId)
                    .setParameter("leaseToken", leaseToken)
                    .setParameter("partition", kafkaPartition)
                    .setParameter("offset", kafkaOffset)
                    .getSingleResult();
            return Boolean.TRUE.equals(result);
        });
        return Boolean.TRUE.equals(completed);
    }

    public String fail(
            UUID outboxId,
            UUID leaseToken,
            boolean retryable,
            Instant nextAttemptAt,
            String errorCode,
            String errorMessage) {
        Objects.requireNonNull(outboxId, "outboxId required");
        Objects.requireNonNull(leaseToken, "leaseToken required");
        OffsetDateTime nextAttempt = nextAttemptAt == null
                ? null
                : OffsetDateTime.ofInstant(nextAttemptAt, ZoneOffset.UTC);
        return txTemplate.execute(status -> {
            constrainOutboxTx();
            Object result = em.createNativeQuery("""
                    SELECT repository.fail_repository_event_outbox(
                        :outboxId, :leaseToken, :retryable, :nextAttemptAt, :errorCode, :errorMessage)
                    """)
                    .setParameter("outboxId", outboxId)
                    .setParameter("leaseToken", leaseToken)
                    .setParameter("retryable", retryable)
                    .setParameter("nextAttemptAt", nextAttempt)
                    .setParameter("errorCode", errorCode)
                    .setParameter("errorMessage", errorMessage)
                    .getSingleResult();
            return result == null ? null : result.toString();
        });
    }

    private void constrainOutboxTx() {
        em.createNativeQuery(
                "SELECT set_config('statement_timeout','2000ms',true), set_config('lock_timeout','1000ms',true)")
                .getSingleResult();
    }
}
