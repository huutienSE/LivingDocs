package com.livingdocs.analysis.repository;

import com.livingdocs.analysis.entity.AnalysisFindingEntity;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AnalysisFindingRepository extends JpaRepository<AnalysisFindingEntity, UUID> {

	@Query(value = """
			SELECT DISTINCT ON (f.drift_issue_id) f.*
			FROM intelligence.analysis_findings f
			JOIN intelligence.drift_evidence e ON e.tenant_id = f.tenant_id AND e.finding_id = f.finding_id
			WHERE f.tenant_id = :tenantId AND f.drift_issue_id IN (:issues)
				AND e.observation_kind IN ('MISMATCH_DETECTED', 'MISMATCH_ANALYZED')
			ORDER BY f.drift_issue_id, e.observed_at DESC, e.drift_evidence_id DESC
			""", nativeQuery = true)
	List<AnalysisFindingEntity> latestMismatchFindings(UUID tenantId, Collection<UUID> issues);

	@Query("""
			SELECT f FROM AnalysisFindingEntity f
			WHERE f.tenantId = :tenantId
				AND f.findingId IN :findingIds
			""")
	List<AnalysisFindingEntity> findScopedByFindingIds(
			@Param("tenantId") UUID tenantId,
			@Param("findingIds") Collection<UUID> findingIds);

	@Query("""
			SELECT f FROM AnalysisFindingEntity f
			WHERE f.tenantId = :tenantId
				AND f.jobId = :jobId
				AND f.deterministicFindingKey = :deterministicFindingKey
			""")
	Optional<AnalysisFindingEntity> findScopedByJobAndKey(
			@Param("tenantId") UUID tenantId,
			@Param("jobId") UUID jobId,
			@Param("deterministicFindingKey") String deterministicFindingKey);

	@Query("""
			SELECT f FROM AnalysisFindingEntity f
			WHERE f.tenantId = :tenantId AND f.jobId = :jobId
			ORDER BY f.deterministicFindingKey ASC
			""")
	List<AnalysisFindingEntity> findScopedByJobId(
			@Param("tenantId") UUID tenantId,
			@Param("jobId") UUID jobId);
}
