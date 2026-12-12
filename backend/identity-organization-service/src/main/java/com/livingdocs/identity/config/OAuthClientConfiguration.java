package com.livingdocs.identity.config;

import com.fasterxml.jackson.core.type.TypeReference;
import com.livingdocs.identity.dto.response.LoginResponse;
import com.livingdocs.identity.dto.response.OAuthLinkResponse;
import com.livingdocs.identity.dto.response.OAuthReauthenticationResponse;
import com.livingdocs.identity.dto.response.OAuthStartResponse;
import com.livingdocs.identity.dto.response.ProblemResponse;
import com.livingdocs.identity.dto.response.SuccessResponse;
import com.livingdocs.identity.exception.OAuthException;
import com.livingdocs.identity.security.*;

import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;

import jakarta.servlet.http.HttpServletRequest;

import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.client.web.*;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

import java.lang.reflect.Type;
import java.net.URI;
import java.util.List;

@Configuration
@ConditionalOnProperty(name = "livingdocs.security.oauth.enabled", havingValue = "true")
@EnableConfigurationProperties(OAuthProperties.class)
public class OAuthClientConfiguration {
    @Bean
    OpenApiCustomizer oauthProtocolDocumentation(
            @Value("${livingdocs.security.oauth.github.enabled:false}") boolean githubEnabled,
            @Value("${livingdocs.security.oauth.google.enabled:false}") boolean googleEnabled) {
        return api -> {
            var callback =
                    new Operation()
                            .operationId("OAuthProviderCallback")
                            .summary("Provider protocol callback (feature-gated)")
                            .addParametersItem(
                                    new Parameter()
                                            .name("provider")
                                            .in("path")
                                            .required(true)
                                            .schema(new StringSchema()))
                            .responses(
                                    new ApiResponses()
                                            .addApiResponse(
                                                    "303",
                                                    new ApiResponse()
                                                            .description(
                                                                    "Fixed same-origin completion"
                                                                        + " redirect; no tokens"))
                                            .addApiResponse(
                                                    "400",
                                                    new ApiResponse()
                                                            .description("OAuth rejected")));
            var union = new ComposedSchema();
            for (Type type :
                    List.of(
                            new TypeReference<SuccessResponse<LoginResponse>>() {}.getType(),
                            new TypeReference<
                                    SuccessResponse<OAuthReauthenticationResponse>>() {}.getType(),
                            new TypeReference<SuccessResponse<OAuthLinkResponse>>() {}.getType())) {
                var resolved =
                        ModelConverters.getInstance()
                                .resolveAsResolvedSchema(
                                        new AnnotatedType(type).resolveAsRef(true));
                resolved.referencedSchemas.forEach(
                        (name, schema) -> api.getComponents().addSchemas(name, schema));
                union.addOneOfItem(resolved.schema);
            }
            api.getPaths()
                    .get("/api/v1/auth/oauth/complete")
                    .getPost()
                    .getResponses()
                    .addApiResponse(
                            "200",
                            new ApiResponse()
                                    .description("Login, proof or linking success; no-store")
                                    .content(
                                            new Content()
                                                    .addMediaType(
                                                            "application/json",
                                                            new MediaType().schema(union))));
            api.path("/api/v1/auth/{provider}/callback", new PathItem().get(callback));
            if (githubEnabled || googleEnabled) {
                var resolved =
                        ModelConverters.getInstance()
                                .resolveAsResolvedSchema(
                                        new AnnotatedType(
                                                        new TypeReference<
                                                                SuccessResponse<
                                                                        OAuthStartResponse>>() {}.getType())
                                                .resolveAsRef(true));
                resolved.referencedSchemas.forEach(
                        (name, schema) -> api.getComponents().addSchemas(name, schema));
                var startContent =
                        new Content()
                                .addMediaType(
                                        "application/json",
                                        new MediaType().schema(resolved.schema));
                var startResponse =
                        new ApiResponse()
                                .description("Authorization URL and expiry; no-store")
                                .content(startContent);
                if (githubEnabled) {
                    var start =
                            new Operation()
                                    .operationId("api005_get")
                                    .summary("GitHub OAuth start (opt-in)")
                                    .responses(
                                            new ApiResponses()
                                                    .addApiResponse("200", startResponse));
                    api.path("/api/v1/auth/github/start", new PathItem().get(start));
                    api.path(
                            "/api/v1/auth/github/callback",
                            new PathItem()
                                    .get(
                                            new Operation()
                                                    .operationId("api006_get")
                                                    .summary("GitHub OAuth callback (opt-in)")
                                                    .responses(callback.getResponses())));
                }
                if (googleEnabled) {
                    var problem =
                            ModelConverters.getInstance()
                                    .resolveAsResolvedSchema(
                                            new AnnotatedType(ProblemResponse.class)
                                                    .resolveAsRef(true));
                    problem.referencedSchemas.forEach(
                            (name, schema) -> api.getComponents().addSchemas(name, schema));
                    var problemResponse =
                            new ApiResponse()
                                    .description("RFC 9457 problem response")
                                    .content(
                                            new Content().addMediaType(
                                                    "application/problem+json",
                                                    new MediaType().schema(problem.schema)));
                    var startResponses = new ApiResponses().addApiResponse("200", startResponse);
                    var callbackResponses =
                            new ApiResponses()
                                    .addApiResponse(
                                            "303",
                                            new ApiResponse()
                                                    .description("Fixed same-origin completion redirect")
                                                    .addHeaderObject(
                                                            "Location",
                                                            new Header().schema(
                                                                    new StringSchema().format("uri"))));
                    for (String status : List.of("400", "401", "403", "404", "409", "422")) {
                        startResponses.addApiResponse(status, problemResponse);
                        callbackResponses.addApiResponse(status, problemResponse);
                    }
                    api.path(
                            "/api/v1/auth/google/start",
                            new PathItem()
                                    .get(
                                            new Operation()
                                                    .operationId("OAuthGoogleStart")
                                                    .summary("Google OIDC start (opt-in)")
                                                    .security(List.of())
                                                    .responses(startResponses)));
                    api.path(
                            "/api/v1/auth/google/callback",
                            new PathItem()
                                    .get(
                                            new Operation()
                                                    .operationId("OAuthGoogleCallback")
                                                    .summary("Google OIDC callback (opt-in)")
                                                    .security(List.of())
                                                    .responses(callbackResponses)));
                }
            }
        };
    }

    @Bean
    OAuthContextCodec oauthCodec(OAuthProperties p) throws Exception {
        URI origin = URI.create(p.getOrigin());

        if (!"https".equals(origin.getScheme())
                || origin.getHost() == null
                || origin.getUserInfo() != null
                || !p.getOrigin().equals("https://" + origin.getRawAuthority())
                || origin.getRawQuery() != null
                || origin.getRawFragment() != null
                || !p.getCompletionUri().equals(p.getOrigin() + "/auth/oauth/complete"))
            throw new IllegalStateException("OAuth requires fixed HTTPS same-origin completion");
        for (String value : p.getAuthorizationResponseIssuers().values()) {
            URI issuer = URI.create(value);
            if (!"https".equals(issuer.getScheme())
                    || issuer.getHost() == null
                    || issuer.getUserInfo() != null
                    || issuer.getRawQuery() != null
                    || issuer.getRawFragment() != null)
                throw new IllegalStateException(
                        "OAuth authorization response issuer requires fixed HTTPS");
        }
        return new OAuthContextCodec(p);
    }

    @Bean
    OAuthRateLimiter oauthLimiter(StringRedisTemplate redis) {
        return new OAuthRateLimiter(redis);
    }

    @Bean
    OAuth2AuthorizationRequestResolver oauthResolver(
            ClientRegistrationRepository repo, OAuthProperties props) {
        var delegate =
                new DefaultOAuth2AuthorizationRequestResolver(repo, "/disabled-oauth-redirect");
        delegate.setAuthorizationRequestCustomizer(
                OAuth2AuthorizationRequestCustomizers.withPkce());
        return new OAuth2AuthorizationRequestResolver() {
            public OAuth2AuthorizationRequest resolve(HttpServletRequest req) {
                return null;
            }

            public OAuth2AuthorizationRequest resolve(HttpServletRequest req, String id) {
                if (id == null || !id.matches("[a-z0-9-]{1,64}")) throw OAuthException.invalid();
                var reg = repo.findByRegistrationId(id);
                if (reg == null) throw OAuthException.invalid();
                if (!reg.getRedirectUri()
                        .equals(props.getOrigin() + "/api/v1/auth/" + id + "/callback"))
                    throw new IllegalStateException(
                            "OAuth redirect must match configured public origin");
                for (String url :
                        new String[] {
                            reg.getRedirectUri(),
                            reg.getProviderDetails().getAuthorizationUri(),
                            reg.getProviderDetails().getTokenUri(),
                            reg.getProviderDetails().getUserInfoEndpoint().getUri()
                        })
                    if (url != null && !url.isEmpty() && !url.startsWith("https://"))
                        throw new IllegalStateException("OAuth endpoints require HTTPS");
                return delegate.resolve(req, id);
            }
        };
    }
}
