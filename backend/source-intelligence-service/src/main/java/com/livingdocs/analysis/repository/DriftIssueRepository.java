package com.livingdocs.analysis.repository;

import com.livingdocs.analysis.entity.DriftIssueEntity;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface DriftIssueRepository
		extends JpaRepository<DriftIssueEntity, UUID>, JpaSpecificationExecutor<DriftIssueEntity> {

	@Query("""
			SELECT i FROM DriftIssueEntity i
			WHERE i.tenantId = :tenantId AND i.driftIssueId = :driftIssueId
			""")
	Optional<DriftIssueEntity> findScopedByIssueId(
			@Param("tenantId") UUID tenantId,
			@Param("driftIssueId") UUID driftIssueId);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("""
			SELECT i FROM DriftIssueEntity i
			WHERE i.tenantId = :tenant AND i.workspaceId = :workspace
				AND i.repositoryConnectionId = :repository AND i.documentId = :document
				AND i.targetKind = :kind AND i.targetRef = :ref
				AND i.state IN ('DETECTED', 'ANALYZED', 'SUGGESTED')
			ORDER BY i.issueIdentityKey
			""")
	List<DriftIssueEntity> lockOpenForDocument(UUID tenant, UUID workspace, UUID repository,
			UUID document, String kind, String ref);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("""
			SELECT i FROM DriftIssueEntity i
			WHERE i.tenantId = :tenantId
				AND i.repositoryConnectionId = :repositoryConnectionId
				AND i.targetKind = :targetKind
				AND i.targetRef = :targetRef
				AND i.issueIdentityKey = :issueIdentityKey
				AND i.state IN ('DETECTED', 'ANALYZED', 'SUGGESTED')
			""")
	Optional<DriftIssueEntity> findOpenForUpdate(
			@Param("tenantId") UUID tenantId,
			@Param("repositoryConnectionId") UUID repositoryConnectionId,
			@Param("targetKind") String targetKind,
			@Param("targetRef") String targetRef,
			@Param("issueIdentityKey") String issueIdentityKey);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("""
			SELECT i FROM DriftIssueEntity i
			WHERE i.tenantId = :tenantId
				AND i.repositoryConnectionId = :repositoryConnectionId
				AND i.targetKind = :targetKind
				AND i.targetRef = :targetRef
				AND i.issueIdentityKey IN :issueIdentityKeys
				AND i.state IN ('DETECTED', 'ANALYZED', 'SUGGESTED')
			ORDER BY i.issueIdentityKey ASC
			""")
	List<DriftIssueEntity> findOpenForUpdateByIdentityKeys(
			@Param("tenantId") UUID tenantId,
			@Param("repositoryConnectionId") UUID repositoryConnectionId,
			@Param("targetKind") String targetKind,
			@Param("targetRef") String targetRef,
			@Param("issueIdentityKeys") Collection<String> issueIdentityKeys);

	@Query("""
			SELECT i FROM DriftIssueEntity i
			WHERE i.tenantId = :tenantId
				AND i.repositoryConnectionId = :repositoryConnectionId
				AND i.targetKind = :targetKind
				AND i.targetRef = :targetRef
			ORDER BY i.lastObservedAt DESC, i.driftIssueId ASC
			""")
	List<DriftIssueEntity> findByTargetScope(
			@Param("tenantId") UUID tenantId,
			@Param("repositoryConnectionId") UUID repositoryConnectionId,
			@Param("targetKind") String targetKind,
			@Param("targetRef") String targetRef);
}
