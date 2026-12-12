package com.livingdocs.analysis.controller;

import com.livingdocs.analysis.adapter.S02TargetRefCodec;
import com.livingdocs.analysis.dto.request.RevalidationImpactRequest;
import com.livingdocs.analysis.dto.request.RevalidationImpactRequest.SourceLink;
import com.livingdocs.analysis.dto.response.RevalidationImpactResponse;
import com.livingdocs.analysis.dto.response.S03ReadModels.ApiEnvelope;
import com.livingdocs.analysis.exception.S03ApiException;
import com.livingdocs.analysis.exception.S03ErrorCode;
import com.livingdocs.analysis.service.RevalidationImpactService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class RevalidationImpactController {
	public static final String PATH = "/internal/v1/revalidation/impact";

	private final RevalidationImpactService service;

	@PostMapping(PATH)
	public ResponseEntity<ApiEnvelope<RevalidationImpactResponse>> evaluate(
			@AuthenticationPrincipal Jwt token, @Valid @RequestBody RevalidationImpactRequest request) {
		if (!request.getTenantId().toString().equals(token.getClaim("tenant_id"))
				|| !request.getWorkspaceId().toString().equals(token.getClaim("workspace_id"))
				|| !request.getRepositoryConnectionId().toString().equals(token.getClaim("repository_connection_id"))) {
			throw new S03ApiException(S03ErrorCode.FORBIDDEN, "Service token scope does not match request.");
		}
		try {
			S02TargetRefCodec.toS02Wire(request.getTargetKind(), request.getTargetRef());
		} catch (IllegalArgumentException invalid) {
			throw new S03ApiException(S03ErrorCode.INVALID_REQUEST, "Invalid source target.");
		}
		var links = request.getSourceLinks();
		if (links.stream().map(SourceLink::getSourceLinkId).distinct().count() != links.size()) {
			throw new S03ApiException(S03ErrorCode.INVALID_REQUEST, "Duplicate source link identity.");
		}
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiEnvelope.of(
				"REVALIDATION_IMPACT_EVALUATED", "Revalidation impact evaluated", service.evaluate(request)));
	}
}
