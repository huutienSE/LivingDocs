package com.livingdocs.analysis.service;

import com.livingdocs.analysis.dto.response.S03ReadModels.AnalysisJobEvidenceView;
import com.livingdocs.analysis.dto.response.S03ReadModels.AnalysisJobPageView;
import com.livingdocs.analysis.dto.response.S03ReadModels.AnalysisJobView;
import com.livingdocs.analysis.dto.response.S03ReadModels.DriftEvidenceListView;
import com.livingdocs.analysis.dto.response.S03ReadModels.DriftIssuePageView;
import com.livingdocs.analysis.dto.response.S03ReadModels.DriftIssueView;
import java.util.UUID;

public interface AnalysisReadService {

	record ReadActor(UUID actorIdentityId, String bearerToken, String correlationId) {
	}

	AnalysisJobView getAnalysisJob(ReadActor actor, UUID jobId);

	AnalysisJobPageView listAnalysisJobs(ReadActor actor, UUID repositoryId, int page, int size, String status);

	AnalysisJobEvidenceView getAnalysisJobEvidence(ReadActor actor, UUID jobId);

	DriftIssuePageView listDriftIssues(
			ReadActor actor,
			UUID repositoryId,
			int page,
			int size,
			String state,
			String severity,
			String targetKind);

	DriftIssueView getDriftIssue(ReadActor actor, UUID driftIssueId);

	DriftEvidenceListView getDriftIssueEvidence(ReadActor actor, UUID driftIssueId);
}
