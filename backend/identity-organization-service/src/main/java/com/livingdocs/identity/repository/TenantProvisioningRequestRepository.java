package com.livingdocs.identity.repository;

import com.livingdocs.identity.dto.response.TenantProvisioningRequestView;
import com.livingdocs.identity.entity.TenantProvisioningRequest;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

public interface TenantProvisioningRequestRepository extends Repository<TenantProvisioningRequest, UUID> {
    @Query("""
            select r.requestSha256 from TenantProvisioningRequest r
            where r.requesterIdentityId = :actor and r.idempotencyKey = :key
            """)
    Optional<String> findDigest(@Param("actor") UUID actor, @Param("key") UUID key);

    @Query("""
            select new com.livingdocs.identity.dto.response.TenantProvisioningRequestView(
                r.requestId, r.organizationName, r.purpose, r.status, r.createdAt)
            from TenantProvisioningRequest r where r.requesterIdentityId = :actor and r.idempotencyKey = :key
            """)
    Optional<TenantProvisioningRequestView> findRequest(@Param("actor") UUID actor, @Param("key") UUID key);

    @Query("""
            select new com.livingdocs.identity.dto.response.TenantProvisioningRequestView(
                r.requestId, r.organizationName, r.purpose, r.status, r.createdAt)
            from TenantProvisioningRequest r where r.requesterIdentityId = :actor
            order by r.createdAt desc, r.requestId desc
            """)
    List<TenantProvisioningRequestView> listOwn(@Param("actor") UUID actor, Pageable page);

    long countByRequesterIdentityId(UUID requesterIdentityId);

    @Query(value = """
            SELECT EXISTS (SELECT 1 FROM identity.tenant_memberships
                WHERE identity_id = :actor AND status = 'ACTIVE')
            """, nativeQuery = true)
    boolean hasActiveMembership(@Param("actor") UUID actor);

    // Both the idempotency and open-request indexes arbitrate concurrent submits.
    @Modifying
    @Query(value = """
            INSERT INTO identity.tenant_provisioning_requests
                (requester_identity_id, idempotency_key, request_sha256, organization_name, purpose)
            VALUES (:actor, :key, :digest, :organizationName, :purpose)
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int insertPending(@Param("actor") UUID actor, @Param("key") UUID key, @Param("digest") String digest,
                      @Param("organizationName") String organizationName, @Param("purpose") String purpose);
}
