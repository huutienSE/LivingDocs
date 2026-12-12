package com.livingdocs.document.security;

import com.livingdocs.document.exception.ApiProblems;
import com.livingdocs.document.exception.ReviewErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import java.time.Instant;
import java.util.List;

@Configuration
public class ReviewSecurityConfiguration {
    @Bean("mappingServiceJwtDecoder")
    JwtDecoder mappingServiceJwtDecoder(@Value("${livingdocs.security.issuer-uri:}") String issuer,
                                        @Value("${livingdocs.security.jwk-set-uri:}") String jwks) {
        if (issuer.isBlank() || jwks.isBlank()) {
            return token -> { throw new BadJwtException("Service-token trust is not configured."); };
        }
        var decoder = NimbusJwtDecoder.withJwkSetUri(jwks).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer),
                jwt -> jwt.getExpiresAt() != null && jwt.getAudience().contains("livingdocs-s04-internal")
                        && "service".equals(jwt.getClaimAsString("token_use"))
                        ? OAuth2TokenValidatorResult.success()
                        : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"))));
        return decoder;
    }

    @Bean
    @Order(1)
    SecurityFilterChain mappingServiceChain(HttpSecurity http, ApiProblems problems,
            @org.springframework.beans.factory.annotation.Qualifier("mappingServiceJwtDecoder") JwtDecoder decoder)
            throws Exception {
        return http.securityMatcher("/internal/v1/documents/source-links/lookup", "/internal/v1/documents/context",
                        "/internal/v1/document-candidates", "/internal/v1/document-candidates/*")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.POST, "/internal/v1/documents/source-links/lookup").hasAuthority("document-mapping:lookup")
                        .requestMatchers(HttpMethod.POST, "/internal/v1/documents/context").hasAuthority("document-context:read")
                        .requestMatchers(HttpMethod.POST, "/internal/v1/document-candidates").hasAuthority("document-candidate:write")
                        .requestMatchers(HttpMethod.GET, "/internal/v1/document-candidates/*").hasAuthority("document-candidate:read")
                        .anyRequest().denyAll())
                .exceptionHandling(e -> e.authenticationEntryPoint((request, response, error) ->
                        problems.write(request, response, ReviewErrorCode.UNAUTHENTICATED, "Service token required."))
                        .accessDeniedHandler((request, response, error) -> problems.write(request, response,
                                ReviewErrorCode.REVIEW_FORBIDDEN, "Service operation denied.")))
                .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(decoder).jwtAuthenticationConverter(jwt -> {
                    String operation = jwt.getClaimAsString("operation");
                    String path = jwt.getClaimAsString("http_path");
                    boolean mapping = "workload:s03".equals(jwt.getSubject())
                            && "document-mapping:lookup".equals(operation)
                            && "/internal/v1/documents/source-links/lookup".equals(path);
                    boolean context = "workload:s05".equals(jwt.getSubject())
                            && "document-context:read".equals(operation)
                            && "/internal/v1/documents/context".equals(path)
                            && jwt.getExpiresAt() != null && Instant.now().isBefore(jwt.getExpiresAt());
                    boolean candidateWrite = "workload:s03".equals(jwt.getSubject())
                            && "document-candidate:write".equals(operation)
                            && "/internal/v1/document-candidates".equals(path);
                    boolean candidateRead = "workload:s03".equals(jwt.getSubject())
                            && "document-candidate:read".equals(operation) && path != null
                            && path.matches("/internal/v1/document-candidates/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
                    if (!(mapping || context || candidateWrite || candidateRead)
                            || !(candidateRead ? "GET" : "POST").equals(jwt.getClaimAsString("http_method"))
                            || jwt.hasClaim("action") || jwt.hasClaim("actor_token_sha256")) {
                        throw new BadCredentialsException("Invalid mapping service identity");
                    }
                    return new JwtAuthenticationToken(jwt,
                            List.of(new SimpleGrantedAuthority(operation)));
                }))).build();
    }

    @Bean
    JwtDecoder jwtDecoder(@Value("${livingdocs.security.issuer-uri:}") String issuer,
                          @Value("${livingdocs.security.jwk-set-uri:}") String jwks,
                          @Value("${livingdocs.security.audience:}") String audience) {
        // Missing S01 trust configuration must never enable a bypass.
        if (issuer.isBlank() || jwks.isBlank() || audience.isBlank()) {
            return token -> { throw new BadJwtException("Access-token trust is not configured."); };
        }
        var decoder = NimbusJwtDecoder.withJwkSetUri(jwks).build();
        OAuth2TokenValidator<Jwt> requiredClaims = jwt -> {
            boolean identitySubject = false;
            try {
                identitySubject = java.util.UUID.fromString(jwt.getSubject()).toString().equals(jwt.getSubject());
            } catch (IllegalArgumentException | NullPointerException ignored) {
                // S01 access tokens identify a canonical Identity UUID.
            }
            if (jwt.getExpiresAt() == null || !identitySubject || !jwt.getAudience().contains(audience)) {
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
            }
            return OAuth2TokenValidatorResult.success();
        };
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer), requiredClaims));
        return decoder;
    }

    @Bean
    @Order(2)
    SecurityFilterChain securityFilterChain(HttpSecurity http, ApiProblems problems,
            @org.springframework.beans.factory.annotation.Qualifier("jwtDecoder") JwtDecoder accessDecoder,
            org.springframework.core.env.Environment environment) throws Exception {
        var entryPoint = (AuthenticationEntryPoint) (request, response, exception) -> {
            response.setHeader("WWW-Authenticate", "Bearer");
            problems.write(request, response, ReviewErrorCode.UNAUTHENTICATED, "A valid access token is required.");
        };
        return http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers(new ManagementScrapeRequestMatcher(environment)).permitAll() // LIV-135
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/v3/api-docs", "/v3/api-docs.yaml").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/workspaces/{workspaceId}/collections").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/workspaces/{workspaceId}/collections").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/workspaces/{workspaceId}/templates").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/workspaces/{workspaceId}/templates").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/templates/{templateId}").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.PATCH, "/api/v1/templates/{templateId}").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/workspaces/{workspaceId}/documents").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/workspaces/{workspaceId}/documents").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/documents/{documentId}/versions").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/documents/{documentId}", "/api/v1/documents/{documentId}/versions").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/documents/{documentId}/source-links").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.PUT, "/api/v1/documents/{documentId}/source-links").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/v1/document-versions/{versionId}/revalidations").authenticated()
                        .requestMatchers("/api/v1/document-versions/**", "/api/v1/review-queue").authenticated()
                        .requestMatchers(org.springframework.http.HttpMethod.GET, "/api/v1/approval-queue").authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(e -> e.authenticationEntryPoint(entryPoint).accessDeniedHandler((request, response, exception) ->
                        problems.write(request, response, ReviewErrorCode.REVIEW_FORBIDDEN, "Access denied.")))
                .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(accessDecoder)).authenticationEntryPoint(entryPoint)).build();
    }
}
