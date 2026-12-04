package com.livingdocs.document.repository;
import com.livingdocs.document.entity.ReviewCommentEntity;
import java.util.UUID;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.JpaRepository;
/** Canonical append-only feedback; runtime DB permissions forbid UPDATE and DELETE. */
public interface ReviewCommentJpaRepository extends JpaRepository<ReviewCommentEntity,UUID> {
    Page<ReviewCommentEntity> findByTenantIdAndVersionId(UUID tenantId, UUID versionId, Pageable page);
}
