package com.livingdocs.document.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Page;
import com.livingdocs.document.entity.DocumentVersionEntity;
import com.livingdocs.document.model.DocumentState;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Used within the adapter's mandatory tenant transaction, after acquiring scope locks. */
public interface DocumentVersionJpaRepository extends JpaRepository<DocumentVersionEntity, UUID> {
    Page<DocumentVersionEntity> findByTenantIdAndDocumentId(
            UUID tenantId, UUID documentId, Pageable pageable);
    Optional<DocumentVersionEntity> findFirstByTenantIdAndDocumentIdOrderByVersionNoDesc(UUID tenantId, UUID documentId);

    Optional<DocumentVersionEntity> findFirstByTenantIdAndDocumentIdAndVersionNoLessThanAndStateInOrderByVersionNoDesc(
            UUID tenantId, UUID documentId, int versionNo, Collection<DocumentState> states);

    @Query("""
            SELECT v.documentId, v.id FROM DocumentVersionEntity v
            WHERE v.tenantId = :tenantId
              AND v.documentId IN :documentIds
              AND v.versionNo = (
                  SELECT MAX(v2.versionNo) FROM DocumentVersionEntity v2
                  WHERE v2.tenantId = v.tenantId AND v2.documentId = v.documentId
              )
            """)
    List<Object[]> findLatestVersionIdsByTenantIdAndDocumentIds(
            @Param("tenantId") UUID tenantId,
            @Param("documentIds") Collection<UUID> documentIds);
}
