package com.livingdocs.document.repository;

import com.livingdocs.document.entity.ReviewHistoryEntry;
import java.util.UUID;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReviewHistoryJpaRepository extends JpaRepository<ReviewHistoryEntry, String> {
    Page<ReviewHistoryEntry> findByTenantIdAndVersionId(UUID tenantId, UUID versionId, Pageable page);
}
