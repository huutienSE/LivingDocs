package com.livingdocs.config;

import java.time.Duration;
import java.util.UUID;
import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Configuration for the S02 Transactional Outbox relay and Kafka producer. */
@Getter
@ConfigurationProperties("livingdocs.outbox")
public final class OutboxRelayProperties {
    private final boolean enabled;
    private final String topic;
    private final int partitions;
    private final short replicationFactor;
    private final boolean autoCreateTopic;
    private final int batchSize;
    private final Duration pollDelay;
    private final Duration leaseDuration;
    private final Duration sendTimeout;
    private final Duration baseRetryDelay;
    private final Duration maxRetryDelay;
    private final int maxAttempts;
    private final String workerId;

    public OutboxRelayProperties(
            Boolean enabled,
            String topic,
            Integer partitions,
            Short replicationFactor,
            Boolean autoCreateTopic,
            Integer batchSize,
            Duration pollDelay,
            Duration leaseDuration,
            Duration sendTimeout,
            Duration baseRetryDelay,
            Duration maxRetryDelay,
            Integer maxAttempts,
            String workerId) {
        this.enabled = Boolean.TRUE.equals(enabled);
        this.topic = (topic == null || topic.isBlank()) ? "livingdocs.repository.events.v1" : topic.trim();
        this.partitions = partitions == null ? 3 : partitions;
        this.replicationFactor = replicationFactor == null ? (short) 1 : replicationFactor;
        this.autoCreateTopic = autoCreateTopic == null || autoCreateTopic;
        this.batchSize = batchSize == null ? 25 : batchSize;
        this.pollDelay = pollDelay == null ? Duration.ofMillis(1000) : pollDelay;
        this.leaseDuration = leaseDuration == null ? Duration.ofSeconds(30) : leaseDuration;
        this.sendTimeout = sendTimeout == null ? Duration.ofSeconds(5) : sendTimeout;
        this.baseRetryDelay = baseRetryDelay == null ? Duration.ofSeconds(1) : baseRetryDelay;
        this.maxRetryDelay = maxRetryDelay == null ? Duration.ofSeconds(60) : maxRetryDelay;
        this.maxAttempts = maxAttempts == null ? 20 : maxAttempts;
        this.workerId = (workerId == null || workerId.isBlank())
                ? "s02-outbox-" + UUID.randomUUID()
                : workerId.trim();

        if (this.partitions <= 0 || this.replicationFactor <= 0 || this.batchSize <= 0 || this.batchSize > 100
                || this.maxAttempts <= 0
                || this.topic.length() > 255 || this.workerId.length() > 128
                || this.pollDelay.isZero() || this.pollDelay.isNegative()
                || this.leaseDuration.isZero() || this.leaseDuration.isNegative()
                || this.sendTimeout.isZero() || this.sendTimeout.isNegative()
                || this.baseRetryDelay.isZero() || this.baseRetryDelay.isNegative()
                || this.maxRetryDelay.compareTo(this.baseRetryDelay) < 0) {
            throw new IllegalArgumentException("Outbox relay properties must have valid positive bounds");
        }
    }
}
