package com.livingdocs.identity.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(schema = "identity", name = "tenant_provisioning_requests")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TenantProvisioningRequest {
    @Id @Column(name = "request_id")
    private UUID requestId;
    @Column(name = "requester_identity_id", nullable = false)
    private UUID requesterIdentityId;
    @Column(name = "idempotency_key", nullable = false)
    private UUID idempotencyKey;
    @Column(name = "request_sha256", nullable = false, length = 64)
    private String requestSha256;
    @Column(name = "organization_name", nullable = false, length = 255)
    private String organizationName;
    @Column(length = 500)
    private String purpose;
    @Column(nullable = false, length = 16)
    private String status;
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
    @Version @Column(name = "row_version", nullable = false)
    private long rowVersion;
}
