package com.livingdocs.identity.security;

import com.livingdocs.identity.config.OAuthProperties;
import com.livingdocs.identity.exception.OAuthException;
import com.livingdocs.identity.service.GitHubOAuthUserService;
import com.livingdocs.identity.service.OAuthFlowService;

import jakarta.servlet.http.*;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.*;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.NullSecurityContextRepository;

@Configuration
@ConditionalOnProperty(name = "livingdocs.security.oauth.enabled", havingValue = "true")
public class OAuthSecurityConfiguration {
    @Bean
    @Order(-1)
    SecurityFilterChain oauthChain(
            HttpSecurity http,
            OAuthFlowService flow,
            OAuthProperties props,
            JdbcTemplate jdbc,
            ObjectProvider<GitHubOAuthUserService> githubUsers,
            ObjectProvider<OidcUserService> oidcUsers)
            throws Exception {
        var transientClients =
                new OAuth2AuthorizedClientRepository() {
                    public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(
                            String id, Authentication a, HttpServletRequest r) {
                        return null;
                    }

                    public void saveAuthorizedClient(
                            OAuth2AuthorizedClient c,
                            Authentication a,
                            HttpServletRequest r,
                            HttpServletResponse s) {}

                    public void removeAuthorizedClient(
                            String id,
                            Authentication a,
                            HttpServletRequest r,
                            HttpServletResponse s) {}
                };
        return http.securityMatcher(
                        "/api/v1/auth/*/start",
                        "/api/v1/auth/*/callback",
                        "/api/v1/auth/*/link/start",
                        "/api/v1/auth/*/reauthentication/start",
                        "/api/v1/auth/oauth/complete",
                        "/api/v1/auth/oauth/reauthenticate")
                .csrf(c -> c.disable())
                .requestCache(c -> c.disable())
                .sessionManagement(c -> c.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .securityContext(
                        c -> c.securityContextRepository(new NullSecurityContextRepository()))
                .authorizeHttpRequests(
                        c ->
                                c.requestMatchers(
                                                "/api/v1/auth/*/link/start",
                                                "/api/v1/auth/*/reauthentication/start",
                                                "/api/v1/auth/oauth/reauthenticate")
                                        .authenticated()
                                        .anyRequest()
                                        .permitAll())
                .exceptionHandling(
                        e ->
                                e.authenticationEntryPoint(
                                                (req, res, error) ->
                                                        OAuthAuthenticationHandlers.problem(
                                                                req, res, 401))
                                        .accessDeniedHandler(
                                                (req, res, error) ->
                                                        OAuthAuthenticationHandlers.problem(
                                                                req, res, 403)))
                .addFilterAfter(
                        new AccessTokenLifecycleGuard(jdbc, OAuthAuthenticationHandlers::problem),
                        BearerTokenAuthenticationFilter.class)
                .oauth2ResourceServer(
                        c ->
                                c.jwt(j -> {})
                                        .authenticationEntryPoint(
                                                (req, res, error) ->
                                                        OAuthAuthenticationHandlers.problem(
                                                                req, res, 401)))
                .oauth2Login(
                        c ->
                                c.authorizedClientRepository(transientClients)
                                        .userInfoEndpoint(
                                                info -> {
                                                    githubUsers.ifAvailable(info::userService);
                                                    oidcUsers.ifAvailable(info::oidcUserService);
                                                })
                                        .authorizationEndpoint(
                                                a ->
                                                        a.baseUri("/disabled-oauth-redirect")
                                                                .authorizationRequestRepository(
                                                                        new OAuthAuthorizationRequestRepository(
                                                                                flow)))
                                        .redirectionEndpoint(
                                                a -> a.baseUri("/api/v1/auth/*/callback"))
                                        .successHandler(
                                                (req, res, auth) -> {
                                                    try {
                                                        flow.verified(
                                                                req,
                                                                (OAuth2User) auth.getPrincipal());
                                                    } catch (RuntimeException rejected) {
                                                        if (browserLoginCallback(req)) {
                                                            String code = rejectionCode(rejected);
                                                            flow.failed(req, code);
                                                            redirect(res, props);
                                                        } else {
                                                            flow.failed(req);
                                                            OAuthAuthenticationHandlers.problem(
                                                                    req, res, 400);
                                                        }
                                                        return;
                                                    }
                                                    res.setHeader("Cache-Control", "no-store");
                                                    res.setHeader("Referrer-Policy", "no-referrer");
                                                    res.setStatus(303);
                                                    res.setHeader(
                                                            "Location", props.getCompletionUri());
                                                })
                                        .failureHandler(
                                                (req, res, error) -> {
                                                    if (browserLoginCallback(req)) {
                                                        String upstream = rejectionCode(error);
                                                        String code =
                                                                "access_denied".equals(upstream)
                                                                        ? "OAUTH_CONSENT_DENIED"
                                                                        : upstream;
                                                        flow.failed(req, code);
                                                        redirect(res, props);
                                                    } else {
                                                        flow.failed(req);
                                                        OAuthAuthenticationHandlers.problem(
                                                                req, res, 400);
                                                    }
                                                }))
                .build();
    }

    private static String rejectionCode(RuntimeException error) {
        if (error instanceof OAuthException rejected) return rejected.getCode();
        if (error instanceof OAuth2AuthenticationException rejected)
            return rejected.getError().getErrorCode();
        return "OAUTH_REQUEST_INVALID";
    }

    private static boolean browserLoginCallback(HttpServletRequest request) {
        return "/api/v1/auth/github/callback".equals(request.getRequestURI())
                || "/api/v1/auth/google/callback".equals(request.getRequestURI());
    }

    private static void redirect(HttpServletResponse response, OAuthProperties props) {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setStatus(303);
        response.setHeader("Location", props.getCompletionUri());
    }
}
