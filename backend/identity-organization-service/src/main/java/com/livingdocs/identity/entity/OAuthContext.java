package com.livingdocs.identity.entity;

import jakarta.persistence.*;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(schema = "identity", name = "oauth_contexts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OAuthContext {
    @Id private UUID id;

    @Column(nullable = false, length = 64)
    private String stateHash;

    @Column(nullable = false, length = 64)
    private String browserHash;

    @Column(nullable = false, length = 64)
    private String csrfHash;

    @Column(nullable = false, length = 64)
    private String provider;

    @Column(nullable = false, length = 16)
    private String purpose;

    @Column(nullable = false, length = 24)
    private String status;

    @Column(nullable = false, columnDefinition = "text")
    private String payload;

    private UUID actorId;
    private UUID sessionId;

    @Column(length = 64)
    private String proofHash;

    @Column(nullable = false)
    private Instant expiresAt;

    @Version private long version;

    public OAuthContext(
            UUID id,
            String state,
            String browser,
            String csrf,
            String provider,
            String purpose,
            String payload,
            UUID actor,
            UUID session) {
        this.id = id;
        stateHash = state;
        browserHash = browser;
        csrfHash = csrf;
        this.provider = provider;
        this.purpose = purpose;
        this.payload = payload;
        actorId = actor;
        sessionId = session;
        status = "PENDING";
        expiresAt = Instant.now().plusSeconds(600);
    }

    public void transition(String status, String payload) {
        this.status = status;
        this.payload = payload;
    }

    public void verified(String payload) {
        transition("VERIFIED", payload);
        Instant limit = Instant.now().plusSeconds(60);
        if (limit.isBefore(expiresAt)) expiresAt = limit;
    }

    public void proof(String hash) {
        proofHash = hash;
        status = "PROVEN";
        payload = "";
        expiresAt = Instant.now().plusSeconds(300);
    }

    public void consume() {
        transition("CONSUMED", "");
        proofHash = null;
    }
}
