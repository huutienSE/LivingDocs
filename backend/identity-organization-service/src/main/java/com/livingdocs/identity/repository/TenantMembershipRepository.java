package com.livingdocs.identity.repository;

import com.livingdocs.identity.entity.TenantMembership;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TenantMembershipRepository extends JpaRepository<TenantMembership, UUID> {
    List<TenantMembership> findByTenantIdOrderByJoinedAtAsc(UUID tenantId);
    @Query("select m from TenantMembership m where m.tenantId = :tenantId and m.identityId = :identityId and m.status = 'ACTIVE'")
    Optional<TenantMembership> findActive(@Param("tenantId") UUID tenantId, @Param("identityId") UUID identityId);
}
