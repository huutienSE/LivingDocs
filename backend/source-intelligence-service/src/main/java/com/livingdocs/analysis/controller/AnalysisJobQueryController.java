package com.livingdocs.analysis.controller;

import com.livingdocs.analysis.dto.response.S03ReadModels.AnalysisJobEvidenceView;
import com.livingdocs.analysis.dto.response.S03ReadModels.AnalysisJobPageView;
import com.livingdocs.analysis.dto.response.S03ReadModels.AnalysisJobView;
import com.livingdocs.analysis.dto.response.S03ReadModels.ApiEnvelope;
import com.livingdocs.analysis.service.AnalysisReadService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequiredArgsConstructor
@SecurityRequirement(name = "bearerAuth")
public class AnalysisJobQueryController {

	private final AnalysisReadService readService;

	@GetMapping(value = "/api/v1/analysis-jobs/{jobId}", produces = MediaType.APPLICATION_JSON_VALUE)
	@Operation(operationId = "api078_get", summary = "Trạng thái analysis job")
	public ResponseEntity<ApiEnvelope<AnalysisJobView>> getJob(
			@PathVariable UUID jobId,
			@AuthenticationPrincipal Jwt jwt,
			HttpServletRequest request) {
		AnalysisJobView view = readService.getAnalysisJob(S03ReadActorSupport.from(jwt, request), jobId);
		return ResponseEntity.ok()
				.cacheControl(CacheControl.noStore())
				.body(ApiEnvelope.of("ANALYSIS_JOB_LOADED", "Analysis job loaded", view));
	}

	@GetMapping(value = "/api/v1/repositories/{repositoryId}/analysis-jobs", produces = MediaType.APPLICATION_JSON_VALUE)
	@Operation(operationId = "api079_get", summary = "Danh sách analysis jobs")
	public ResponseEntity<ApiEnvelope<AnalysisJobPageView>> listJobs(
			@PathVariable UUID repositoryId,
			@RequestParam(defaultValue = "0") @Min(0) int page,
			@RequestParam(defaultValue = "20") @Min(1) int size,
			@RequestParam(required = false) String status,
			@AuthenticationPrincipal Jwt jwt,
			HttpServletRequest request) {
		AnalysisJobPageView pageView = readService.listAnalysisJobs(
				S03ReadActorSupport.from(jwt, request), repositoryId, page, size, status);
		return ResponseEntity.ok()
				.cacheControl(CacheControl.noStore())
				.body(ApiEnvelope.of("ANALYSIS_JOBS_LOADED", "Analysis jobs loaded", pageView));
	}

	@GetMapping(value = "/api/v1/analysis-jobs/{jobId}/evidence", produces = MediaType.APPLICATION_JSON_VALUE)
	@Operation(operationId = "api081_get", summary = "Analysis evidence")
	public ResponseEntity<ApiEnvelope<AnalysisJobEvidenceView>> getJobEvidence(
			@PathVariable UUID jobId,
			@AuthenticationPrincipal Jwt jwt,
			HttpServletRequest request) {
		AnalysisJobEvidenceView evidence = readService.getAnalysisJobEvidence(
				S03ReadActorSupport.from(jwt, request), jobId);
		return ResponseEntity.ok()
				.cacheControl(CacheControl.noStore())
				.body(ApiEnvelope.of("ANALYSIS_JOB_EVIDENCE_LOADED", "Analysis job evidence loaded", evidence));
	}
}
