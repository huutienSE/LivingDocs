package com.livingdocs.service.impl;

import com.livingdocs.config.OutboxRelayProperties;
import com.livingdocs.kafka.OutboxEventPublisher;
import com.livingdocs.kafka.OutboxEventPublisher.OutboxPublishException;
import com.livingdocs.kafka.OutboxEventPublisher.OutboxRecord;
import com.livingdocs.repository.OutboxRepository;
import com.livingdocs.service.OutboxRelayService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Claims due outbox rows with SKIP LOCKED leases, relays immutable C1 events
 * to Kafka, and schedules bounded exponential backoff on broker outage.
 */
@Service
@ConditionalOnProperty(name = "livingdocs.outbox.enabled", havingValue = "true")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class OutboxRelayServiceImpl implements OutboxRelayService {
    private static final Logger LOG = LoggerFactory.getLogger(OutboxRelayServiceImpl.class);

    private final OutboxRepository outboxRepository;
    private final OutboxEventPublisher publisher;
    private final OutboxRelayProperties properties;
    private final Clock clock;

    @Autowired
    public OutboxRelayServiceImpl(
            OutboxRepository outboxRepository,
            OutboxEventPublisher publisher,
            OutboxRelayProperties properties) {
        this(outboxRepository, publisher, properties, Clock.systemUTC());
    }

    OutboxRelayServiceImpl(
            OutboxRepository outboxRepository,
            OutboxEventPublisher publisher,
            OutboxRelayProperties properties,
            Clock clock) {
        this.outboxRepository = outboxRepository;
        this.publisher = publisher;
        this.properties = properties;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${livingdocs.outbox.poll-delay:1000}")
    public void pollAndRelay() {
        try {
            drainOnce();
        } catch (RuntimeException ex) {
            LOG.warn("Outbox relay poll cycle failed: {}", ex.getMessage());
        }
    }

    @Override
    public RelayReport drainOnce() {
        int leaseSeconds = (int) Math.max(1L, properties.getLeaseDuration().toSeconds());
        List<OutboxRecord> claimed = outboxRepository.claim(
                properties.getWorkerId(),
                properties.getBatchSize(),
                leaseSeconds);
        int published = 0;
        int retried = 0;
        int dead = 0;

        for (OutboxRecord record : claimed) {
            final OutboxEventPublisher.PublishReceipt receipt;
            try {
                receipt = publisher.publish(record);
            } catch (OutboxPublishException ex) {
                String outcome = handlePublishFailure(record, ex.isRetryable(), ex.getErrorCode(), ex.getMessage());
                if ("DEAD".equals(outcome)) {
                    dead++;
                } else if ("PENDING".equals(outcome)) {
                    retried++;
                }
                continue;
            } catch (RuntimeException ex) {
                String outcome = handlePublishFailure(record, true, "OUTBOX_UNEXPECTED_ERROR", ex.getMessage());
                if ("DEAD".equals(outcome)) {
                    dead++;
                } else if ("PENDING".equals(outcome)) {
                    retried++;
                }
                continue;
            }

            try {
                boolean completed = outboxRepository.complete(
                        record.outboxId(),
                        record.leaseToken(),
                        receipt.partition(),
                        receipt.offset());
                if (completed) {
                    published++;
                } else {
                    LOG.warn("Outbox lease lost before completion for outboxId={}, eventId={}",
                            record.outboxId(), record.eventId());
                }
            } catch (RuntimeException dbEx) {
                // Never call fail() after Kafka ACK; lease expiry will safely recover or re-publish idempotently
                LOG.warn("Failed to mark outboxId={}, eventId={} PUBLISHED after Kafka ACK (partition={}, offset={}): {}",
                        record.outboxId(), record.eventId(), receipt.partition(), receipt.offset(), dbEx.getMessage());
            }
        }
        return new RelayReport(claimed.size(), published, retried, dead);
    }

    private String handlePublishFailure(
            OutboxRecord record,
            boolean retryable,
            String errorCode,
            String errorMessage) {
        Instant nextAttempt = Instant.now(clock).plus(computeBackoff(record.attemptCount()));
        try {
            String status = outboxRepository.fail(
                    record.outboxId(),
                    record.leaseToken(),
                    retryable,
                    nextAttempt,
                    errorCode,
                    errorMessage);
            if ("DEAD".equals(status)) {
                LOG.error("Outbox event moved to DEAD: outboxId={}, eventId={}, attemptCount={}, errorCode={}",
                        record.outboxId(), record.eventId(), record.attemptCount(), errorCode);
            } else if ("PENDING".equals(status)) {
                LOG.warn("Outbox event scheduled for retry: outboxId={}, eventId={}, attemptCount={}, errorCode={}",
                        record.outboxId(), record.eventId(), record.attemptCount(), errorCode);
            } else {
                LOG.warn("Outbox lease lost before failure update for outboxId={}, eventId={}",
                        record.outboxId(), record.eventId());
            }
            return status;
        } catch (RuntimeException dbEx) {
            LOG.warn("Failed to record outbox failure for outboxId={}, eventId={}: {}",
                    record.outboxId(), record.eventId(), dbEx.getMessage());
            return null;
        }
    }

    private Duration computeBackoff(int attemptCount) {
        long baseMs = properties.getBaseRetryDelay().toMillis();
        long maxMs = properties.getMaxRetryDelay().toMillis();
        int shift = Math.max(0, Math.min(attemptCount - 1, 20));
        long delayMs = baseMs;
        for (int i = 0; i < shift; i++) {
            if (delayMs > maxMs / 2) {
                delayMs = maxMs;
                break;
            }
            delayMs *= 2;
        }
        return Duration.ofMillis(Math.min(delayMs, maxMs));
    }
}
