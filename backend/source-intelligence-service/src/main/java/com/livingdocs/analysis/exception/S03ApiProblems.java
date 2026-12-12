package com.livingdocs.analysis.exception;

import com.livingdocs.analysis.security.S03CorrelationFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class S03ApiProblems {

	private static final String PROBLEM_JSON = "application/problem+json";

	private final JsonMapper json;

	public ProblemDetail create(HttpServletRequest request, S03ErrorCode code, String detail) {
		return create(request, code.getStatus(), code.getWireCode(), detail);
	}

	public ProblemDetail create(HttpServletRequest request, HttpStatus status, String wireCode, String detail) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
		problem.setType(URI.create(
				"urn:livingdocs:problem:" + wireCode.toLowerCase(Locale.ROOT).replace('_', '-')));
		problem.setInstance(URI.create("urn:uuid:" + UUID.randomUUID()));
		problem.setProperty("code", wireCode);
		Object correlation = request.getAttribute(S03CorrelationFilter.ATTRIBUTE);
		if (correlation == null) {
			correlation = UUID.randomUUID().toString();
		}
		problem.setProperty("correlationId", correlation.toString());
		return problem;
	}

	public void write(HttpServletRequest request, HttpServletResponse response, S03ErrorCode code, String detail)
			throws IOException {
		response.setStatus(code.getStatus().value());
		response.setContentType(PROBLEM_JSON);
		response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
		json.writeValue(response.getOutputStream(), create(request, code, detail));
	}
}
