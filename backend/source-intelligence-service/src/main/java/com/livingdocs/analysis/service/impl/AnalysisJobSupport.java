package com.livingdocs.analysis.service.impl;

import com.livingdocs.analysis.diff.StructuralDiffInput.Intent;
import com.livingdocs.analysis.entity.AnalysisJobEntity;
import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.StaleAttemptException;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Shared immutable binding, attempt lease, and persisted coverage helpers for S03 job services. */
final class AnalysisJobSupport {

	private AnalysisJobSupport() {
	}

	static boolean coreBindingMatches(
			AnalysisJobEntity job,
			UUID workspaceId,
			UUID repoId,
			TargetKind targetKind,
			String targetRef,
			Intent intent,
			Optional<String> comparisonBeforeSha,
			String authoritativeTargetSha,
			String configRevision,
			boolean whitespaceNoImpactEnabled) {
		return Objects.equals(job.getWorkspaceId(), workspaceId)
				&& Objects.equals(job.getRepositoryConnectionId(), repoId)
				&& Objects.equals(job.getTargetKind(), targetKind.name())
				&& Objects.equals(job.getTargetRef(), targetRef)
				&& Objects.equals(job.getComparisonIntent(), intent.name())
				&& Objects.equals(job.getComparisonBeforeSha(), comparisonBeforeSha.orElse(null))
				&& Objects.equals(job.getAuthoritativeTargetSha(), authoritativeTargetSha)
				&& Objects.equals(job.getConfigRevision(), configRevision)
				&& job.isWhitespaceNoImpactEnabled() == whitespaceNoImpactEnabled;
	}

	static boolean ensureActiveOrReclaimLease(
			AnalysisJobEntity job,
			String attemptId,
			Instant leaseExpiresAt,
			Instant now) {
		if (Objects.equals(job.getCurrentAttemptId(), attemptId)) {
			if (!job.hasActiveLeaseFor(attemptId, now)) {
				throw new StaleAttemptException("Lease expired for attempt " + attemptId);
			}
			return false;
		}
		boolean canReclaim = "RETRY_PENDING".equals(job.getStatus())
				|| !job.getLeaseExpiresAt().isAfter(now);
		if (!canReclaim || !leaseExpiresAt.isAfter(now)) {
			throw new StaleAttemptException("Cannot supersede active attempt "
					+ job.getCurrentAttemptId() + " with " + attemptId);
		}
		job.claimRetryAttempt(attemptId, leaseExpiresAt, now);
		return true;
	}

	static boolean parseCompleteCoverage(JsonMapper jsonMapper, String coverageJson) {
		if (coverageJson == null || coverageJson.isBlank() || "{}".equals(coverageJson.trim())) {
			return false;
		}
		try {
			JsonNode root = jsonMapper.readTree(coverageJson);
			return root.path("completeCoverage").asBoolean(false);
		} catch (RuntimeException ex) {
			return false;
		}
	}
}
