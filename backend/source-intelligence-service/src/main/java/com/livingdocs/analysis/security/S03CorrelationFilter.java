package com.livingdocs.analysis.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Binds a validated correlation ID to the request, response header, and SLF4J MDC. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class S03CorrelationFilter extends OncePerRequestFilter {

	public static final String ATTRIBUTE = "s03.correlationId";
	public static final String HEADER = "X-Correlation-ID";
	private static final String MDC_KEY = "correlationId";
	private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");

	@Override
	protected void doFilterInternal(
			HttpServletRequest request,
			HttpServletResponse response,
			FilterChain filterChain) throws ServletException, IOException {
		String incoming = request.getHeader(HEADER);
		String correlationId = incoming != null && VALID_ID.matcher(incoming).matches()
				? incoming
				: UUID.randomUUID().toString();
		request.setAttribute(ATTRIBUTE, correlationId);
		response.setHeader(HEADER, correlationId);
		String previous = MDC.get(MDC_KEY);
		MDC.put(MDC_KEY, correlationId);
		try {
			filterChain.doFilter(request, response);
		} finally {
			if (previous == null) {
				MDC.remove(MDC_KEY);
			} else {
				MDC.put(MDC_KEY, previous);
			}
		}
	}
}
