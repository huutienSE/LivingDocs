package com.livingdocs.identity.entity;

import jakarta.persistence.*;

import lombok.*;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(schema = "identity", name = "external_identities")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ExternalIdentity {
    @Id private UUID id;

    @Column(nullable = false)
    private UUID identityId;

    @Column(nullable = false, length = 64)
    private String provider;

    @Column(nullable = false, length = 512)
    private String issuer;

    @Column(nullable = false, length = 255)
    private String subject;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant lastLoginAt;

    public ExternalIdentity(UUID owner, String provider, String issuer, String subject) {
        id = UUID.randomUUID();
        identityId = owner;
        this.provider = provider;
        this.issuer = issuer;
        this.subject = subject;
        createdAt = lastLoginAt = Instant.now();
    }

    public void recordLogin() {
        lastLoginAt = Instant.now();
    }
}
