package com.livingdocs.config;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.web.client.RestTemplate;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SourceServiceJwtConfiguration.TrustProperties.class)
public class SourceServiceJwtConfiguration {
    private static final Duration JWKS_TIMEOUT = Duration.ofSeconds(2);
    private static final int MAX_JWKS_BYTES = 64 * 1024;
    private static final String AUDIENCE = "livingdocs-s02-internal";

    @Bean
    JwtDecoder sourceServiceJwtDecoder(
            TrustProperties trust,
            @Value("${livingdocs.source.http.allow-insecure-transport:false}") boolean allowInsecure) {
        String jwksUri = trust.jwksUri;
        if (jwksUri.isBlank()) {
            return token -> { throw new JwtException("Source service token trust is not configured"); };
        }
        URI uri = URI.create(jwksUri);
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null || uri.getFragment() != null
                || !("https".equalsIgnoreCase(uri.getScheme())
                     || (allowInsecure && "http".equalsIgnoreCase(uri.getScheme())))) {
            throw new IllegalArgumentException("Source service JWKS must use a trusted HTTPS URL");
        }

        var http = HttpClient.newBuilder().connectTimeout(JWKS_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var requests = new JdkClientHttpRequestFactory(http);
        requests.setReadTimeout(JWKS_TIMEOUT);
        var rest = new RestTemplate(requests);
        rest.getMessageConverters().clear();
        rest.getMessageConverters().add(new StringHttpMessageConverter(StandardCharsets.UTF_8) {
            @Override
            protected String readInternal(Class<? extends String> type, HttpInputMessage message) throws IOException {
                byte[] bytes = message.getBody().readNBytes(MAX_JWKS_BYTES + 1);
                if (bytes.length > MAX_JWKS_BYTES) {
                    throw new IOException("JWKS exceeds the supported size");
                }
                return new String(bytes, StandardCharsets.UTF_8);
            }
        });
        var decoder = NimbusJwtDecoder.withJwkSetUri(uri.toString())
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .restOperations(rest).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtIssuerValidator(trust.issuer), new JwtTimestampValidator(Duration.ZERO),
                SourceServiceJwtConfiguration::validateServiceToken));
        return decoder;
    }

    private static OAuth2TokenValidatorResult validateServiceToken(Jwt jwt) {
        Instant issued = jwt.getIssuedAt();
        Instant starts = jwt.getNotBefore();
        Instant expires = jwt.getExpiresAt();
        Instant now = Instant.now();
        if (!List.of(AUDIENCE).equals(jwt.getAudience())
                || !"service".equals(jwt.getClaims().get("token_use"))
                || !"RS256".equals(jwt.getHeaders().get("alg"))
                || !(jwt.getHeaders().get("kid") instanceof String kid) || kid.isBlank()
                || !(jwt.getClaims().get("jti") instanceof String id) || !isCanonicalUuid(id)
                || issued == null || starts == null || expires == null
                || issued.isAfter(now) || !expires.isAfter(now) || starts.isBefore(issued)
                || !expires.isAfter(starts) || Duration.between(issued, expires).compareTo(Duration.ofSeconds(60)) > 0) {
            return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        }
        return OAuth2TokenValidatorResult.success();
    }

    private static boolean isCanonicalUuid(String text) {
        try {
            return UUID.fromString(text).toString().equals(text);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    @ConfigurationProperties("livingdocs.source.security")
    static final class TrustProperties {
        private final String jwksUri;
        private final String issuer;

        TrustProperties(@DefaultValue("") String serviceJwksUri, @DefaultValue("urn:livingdocs:s01") String serviceIssuer) {
            this.jwksUri = serviceJwksUri == null ? "" : serviceJwksUri;
            this.issuer = serviceIssuer;
        }
    }
}
