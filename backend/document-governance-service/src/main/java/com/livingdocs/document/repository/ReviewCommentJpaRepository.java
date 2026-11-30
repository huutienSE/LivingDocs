package com.livingdocs.document.repository;
import com.livingdocs.document.entity.ReviewCommentEntity;
import java.util.UUID;
import org.springframework.data.domain.*;
import org.springframework.data.repository.Repository;
/** Spring Data JPA read boundary; exposes no mutation methods. */
public interface ReviewCommentJpaRepository extends Repository<ReviewCommentEntity,UUID> {
    Page<ReviewCommentEntity> findByTenantIdAndVersionId(UUID tenantId, UUID versionId, Pageable page);
}
