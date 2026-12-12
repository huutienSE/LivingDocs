package com.livingdocs.analysis.controller;

import com.livingdocs.analysis.exception.S03ApiException;
import com.livingdocs.analysis.exception.S03ErrorCode;
import com.livingdocs.analysis.security.S03CorrelationFilter;
import com.livingdocs.analysis.service.AnalysisReadService.ReadActor;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

final class S03ReadActorSupport {

	private S03ReadActorSupport() {
	}

	static ReadActor from(Jwt jwt, HttpServletRequest request) {
		if (jwt == null || jwt.getSubject() == null || jwt.getTokenValue() == null || jwt.getTokenValue().isBlank()) {
			throw new S03ApiException(S03ErrorCode.UNAUTHENTICATED, "A valid access token is required.");
		}
		UUID actorId;
		try {
			actorId = UUID.fromString(jwt.getSubject());
		} catch (IllegalArgumentException invalid) {
			throw new S03ApiException(S03ErrorCode.UNAUTHENTICATED, "A valid access token is required.");
		}
		Object attr = request.getAttribute(S03CorrelationFilter.ATTRIBUTE);
		return new ReadActor(actorId, jwt.getTokenValue(), attr != null ? attr.toString() : null);
	}
}
