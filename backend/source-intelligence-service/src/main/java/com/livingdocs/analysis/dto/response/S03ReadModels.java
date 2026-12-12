package com.livingdocs.analysis.dto.response;

import com.livingdocs.analysis.model.ControlledDraftWorkflow.Readback;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Safe, read-only HTTP projections aligned with {@code contracts/openapi/s03-intelligence.yaml}. */
public final class S03ReadModels {

	private S03ReadModels() {
	}

	@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
	public record ApiEnvelope<T>(String code, String message, T data) {
		public static <T> ApiEnvelope<T> of(String code, String message, T data) {
			return new ApiEnvelope<>(code, message, data);
		}
	}

	@Schema(name = "SourceBinding")
	public record SourceBindingView(
			UUID repositoryConnectionId,
			String targetKind,
			String targetRef,
			String targetSha,
			String comparisonBeforeSha) {
	}

	@Schema(name = "AnalysisJobView")
	public record AnalysisJobView(
			UUID jobId,
			UUID repositoryId,
			UUID workspaceId,
			SourceBindingView sourceBinding,
			String comparisonIntent,
			String status,
			String resultDisposition,
			String processingStatus,
			String overallOutcome,
			String evidenceStatus,
			Map<String, Object> coverageSummary,
			List<Map<String, Object>> safeDiagnostics,
			Instant createdAt,
			Instant updatedAt,
			Readback aiWorkflow) {
	}

	@Schema(name = "AnalysisJobPage")
	public record AnalysisJobPageView(
			List<AnalysisJobView> items,
			int page,
			int size,
			long totalElements) {
	}

	@Schema(name = "EvidenceLocation")
	public record EvidenceLocationView(
			String sourcePath,
			String symbol,
			Integer startLine,
			Integer endLine) {
	}

	@Schema(name = "AnalysisFindingView")
	public record AnalysisFindingView(
			UUID findingId,
			UUID driftIssueId,
			String unitDisposition,
			String impactOutcome,
			String driftClassification,
			String severityStatus,
			String severity,
			String issueAdmission,
			String primaryReason,
			String evidenceStatus,
			EvidenceLocationView location) {
	}

	@Schema(name = "AnalysisJobEvidence")
	public record AnalysisJobEvidenceView(
			UUID jobId,
			String overallOutcome,
			String evidenceStatus,
			List<AnalysisFindingView> items,
			Readback aiWorkflow) {
	}

	@Schema(name = "DriftIssueView")
	public record DriftIssueView(
			UUID driftIssueId,
			UUID repositoryId,
			UUID workspaceId,
			String targetKind,
			String targetRef,
			UUID documentId,
			String documentVersion,
			String driftClassification,
			String severityStatus,
			String severity,
			String state,
			String openedAtSha,
			String lastObservedSha,
			String lastConsistentSha,
			Instant lastObservedAt,
			boolean revertObserved) {
	}

	@Schema(name = "DriftIssuePage")
	public record DriftIssuePageView(
			List<DriftIssueView> items,
			int page,
			int size,
			long totalElements) {
	}

	@Schema(name = "DriftEvidenceView")
	public record DriftEvidenceView(
			UUID findingId,
			String observationKind,
			String evaluatedTargetSha,
			String documentVersion,
			String documentBoundSha,
			Instant observedAt,
			String impactOutcome,
			String evidenceStatus,
			String primaryReason,
			EvidenceLocationView location) {
	}

	@Schema(name = "DriftEvidenceList")
	public record DriftEvidenceListView(
			UUID driftIssueId,
			List<DriftEvidenceView> items) {
	}
}
