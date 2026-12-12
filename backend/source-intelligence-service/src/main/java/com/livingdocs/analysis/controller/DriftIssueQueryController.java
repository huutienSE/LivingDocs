package com.livingdocs.analysis.controller;

import com.livingdocs.analysis.dto.response.S03ReadModels.ApiEnvelope;
import com.livingdocs.analysis.dto.response.S03ReadModels.DriftEvidenceListView;
import com.livingdocs.analysis.dto.response.S03ReadModels.DriftIssuePageView;
import com.livingdocs.analysis.dto.response.S03ReadModels.DriftIssueView;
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
public class DriftIssueQueryController {

	private final AnalysisReadService readService;

	@GetMapping(value = "/api/v1/repositories/{repositoryId}/drift-issues", produces = MediaType.APPLICATION_JSON_VALUE)
	@Operation(operationId = "api082_get", summary = "Danh sách drift issues")
	public ResponseEntity<ApiEnvelope<DriftIssuePageView>> listIssues(
			@PathVariable UUID repositoryId,
			@RequestParam(defaultValue = "0") @Min(0) int page,
			@RequestParam(defaultValue = "20") @Min(1) int size,
			@RequestParam(required = false) String state,
			@RequestParam(required = false) String severity,
			@RequestParam(required = false) String targetKind,
			@AuthenticationPrincipal Jwt jwt,
			HttpServletRequest request) {
		DriftIssuePageView pageView = readService.listDriftIssues(
				S03ReadActorSupport.from(jwt, request), repositoryId, page, size, state, severity, targetKind);
		return ResponseEntity.ok()
				.cacheControl(CacheControl.noStore())
				.body(ApiEnvelope.of("DRIFT_ISSUES_LOADED", "Drift issues loaded", pageView));
	}

	@GetMapping(value = "/api/v1/drift-issues/{driftIssueId}", produces = MediaType.APPLICATION_JSON_VALUE)
	@Operation(operationId = "api083_get", summary = "Chi tiết drift issue")
	public ResponseEntity<ApiEnvelope<DriftIssueView>> getIssue(
			@PathVariable UUID driftIssueId,
			@AuthenticationPrincipal Jwt jwt,
			HttpServletRequest request) {
		DriftIssueView issue = readService.getDriftIssue(S03ReadActorSupport.from(jwt, request), driftIssueId);
		return ResponseEntity.ok()
				.cacheControl(CacheControl.noStore())
				.body(ApiEnvelope.of("DRIFT_ISSUE_LOADED", "Drift issue loaded", issue));
	}

	@GetMapping(value = "/api/v1/drift-issues/{driftIssueId}/evidence", produces = MediaType.APPLICATION_JSON_VALUE)
	@Operation(operationId = "api085_get", summary = "Evidence của drift issue")
	public ResponseEntity<ApiEnvelope<DriftEvidenceListView>> getIssueEvidence(
			@PathVariable UUID driftIssueId,
			@AuthenticationPrincipal Jwt jwt,
			HttpServletRequest request) {
		DriftEvidenceListView evidence = readService.getDriftIssueEvidence(
				S03ReadActorSupport.from(jwt, request), driftIssueId);
		return ResponseEntity.ok()
				.cacheControl(CacheControl.noStore())
				.body(ApiEnvelope.of("DRIFT_EVIDENCE_LOADED", "Drift evidence loaded", evidence));
	}
}
