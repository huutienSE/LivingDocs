package com.livingdocs.service;

/** Relays persisted repository outbox events to Kafka with bounded retry and lease recovery. */
public interface OutboxRelayService {
    RelayReport drainOnce();

    record RelayReport(int claimedCount, int publishedCount, int retriedCount, int deadLetteredCount) {}
}
