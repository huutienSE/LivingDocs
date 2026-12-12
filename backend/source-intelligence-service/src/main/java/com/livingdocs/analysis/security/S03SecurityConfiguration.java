package com.livingdocs.analysis.security;

import com.livingdocs.analysis.config.ManagementEndpointGuardFilter;
import com.livingdocs.analysis.controller.RevalidationImpactController;
import com.livingdocs.analysis.exception.S03ApiProblems;
import com.livingdocs.analysis.exception.S03ErrorCode;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class S03SecurityConfiguration {

	@Bean
	JwtDecoder jwtDecoder(
			@Value("${livingdocs.security.issuer-uri:}") String issuer,
			@Value("${livingdocs.security.jwk-set-uri:}") String jwks,
			@Value("${livingdocs.security.audience:}") String audience) {
		// Fail closed when S01 trust properties are omitted (never bypass authentication).
		if (issuer.isBlank() || jwks.isBlank() || audience.isBlank()) {
			return token -> {
				throw new BadJwtException("Access-token trust is not configured.");
			};
		}
		NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwks).build();
		OAuth2TokenValidator<Jwt> requiredClaims = jwt -> {
			boolean identitySubject = false;
			try {
				identitySubject = UUID.fromString(jwt.getSubject()).toString().equals(jwt.getSubject());
			} catch (IllegalArgumentException | NullPointerException ignored) {
				// S01 access tokens carry canonical Identity UUID in sub.
			}
			List<String> audiences = jwt.getAudience();
			if (jwt.getExpiresAt() == null || !identitySubject || audiences == null || !audiences.contains(audience)) {
				return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
			}
			return OAuth2TokenValidatorResult.success();
		};
		decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
				JwtValidators.createDefaultWithIssuer(issuer), requiredClaims));
		return decoder;
	}

	@Bean
	JwtDecoder serviceJwtDecoder(
			@Value("${livingdocs.security.issuer-uri:}") String issuer,
			@Value("${livingdocs.security.jwk-set-uri:}") String jwks) {
		if (issuer.isBlank() || jwks.isBlank()) {
			return token -> { throw new BadJwtException("Service trust is not configured."); };
		}
		NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwks).build();
		OAuth2TokenValidator<Jwt> serviceClaims = jwt -> {
			boolean valid = jwt.getExpiresAt() != null
					&& List.of("livingdocs-s03-internal").equals(jwt.getAudience())
					&& "workload:s04".equals(jwt.getSubject())
					&& "service".equals(jwt.getClaim("token_use"))
					&& "revalidation:impact".equals(jwt.getClaim("operation"))
					&& "POST".equals(jwt.getClaim("http_method"))
					&& RevalidationImpactController.PATH.equals(jwt.getClaim("http_path"))
					&& !jwt.hasClaim("action") && !jwt.hasClaim("actor_token_sha256");
			return valid ? OAuth2TokenValidatorResult.success()
					: OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
		};
		decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
				JwtValidators.createDefaultWithIssuer(issuer), serviceClaims));
		return decoder;
	}

	@Bean
	@Order(1)
	SecurityFilterChain internalServiceSecurityFilterChain(HttpSecurity http, S03ApiProblems problems,
			@Qualifier("serviceJwtDecoder") JwtDecoder decoder) throws Exception {
		AuthenticationEntryPoint unauthorized = (request, response, exception) -> {
			response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
			problems.write(request, response, S03ErrorCode.UNAUTHENTICATED, "A valid service token is required.");
		};
		return http.securityMatcher(RevalidationImpactController.PATH)
				.csrf(AbstractHttpConfigurer::disable)
				.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(a -> a.requestMatchers(HttpMethod.POST, RevalidationImpactController.PATH)
						.authenticated().anyRequest().denyAll())
				.exceptionHandling(e -> e.authenticationEntryPoint(unauthorized).accessDeniedHandler(
						(request, response, ex) -> problems.write(request, response, S03ErrorCode.FORBIDDEN, "Access denied.")))
				.oauth2ResourceServer(o -> o.jwt(j -> j.decoder(decoder)).authenticationEntryPoint(unauthorized))
				.build();
	}

	@Bean
	@Order(2)
	SecurityFilterChain securityFilterChain(
			HttpSecurity http,
			S03ApiProblems problems,
			ManagementEndpointGuardFilter managementGuard,
			@Qualifier("jwtDecoder") JwtDecoder accessDecoder) throws Exception {
		AuthenticationEntryPoint entryPoint = (request, response, exception) -> {
			response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
			problems.write(request, response, S03ErrorCode.UNAUTHENTICATED, "A valid access token is required.");
		};
		return http
				.csrf(AbstractHttpConfigurer::disable)
				.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(a -> a
						.requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
						.requestMatchers(request -> managementGuard.isManagementPort(request)
								&& HttpMethod.GET.matches(request.getMethod())
								&& "/actuator/prometheus".equals(request.getRequestURI())).permitAll()
						.requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs.yaml").authenticated()
						.requestMatchers(HttpMethod.GET, "/api/v1/analysis-jobs/{jobId}").authenticated()
						.requestMatchers(HttpMethod.GET, "/api/v1/repositories/{repositoryId}/analysis-jobs").authenticated()
						.requestMatchers(HttpMethod.GET, "/api/v1/analysis-jobs/{jobId}/evidence").authenticated()
						.requestMatchers(HttpMethod.GET, "/api/v1/repositories/{repositoryId}/drift-issues").authenticated()
						.requestMatchers(HttpMethod.GET, "/api/v1/drift-issues/{driftIssueId}").authenticated()
						.requestMatchers(HttpMethod.GET, "/api/v1/drift-issues/{driftIssueId}/evidence").authenticated()
						.anyRequest().denyAll())
				.exceptionHandling(e -> e
						.authenticationEntryPoint(entryPoint)
						.accessDeniedHandler((request, response, exception) ->
								problems.write(request, response, S03ErrorCode.FORBIDDEN, "Access denied.")))
				.oauth2ResourceServer(o -> o
						.jwt(j -> j.decoder(accessDecoder))
						.authenticationEntryPoint(entryPoint))
				.build();
	}
}
