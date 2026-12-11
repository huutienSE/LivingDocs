package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.service.GitHubOAuthUserService;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@ConditionalOnProperty(name = "livingdocs.security.oauth.github.enabled", havingValue = "true")
public class GitHubOAuthUserServiceImpl implements GitHubOAuthUserService {
    private static final ParameterizedTypeReference<Map<String, Object>> PROFILE =
            new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<List<Map<String, Object>>> EMAILS =
            new ParameterizedTypeReference<>() {};
    // Bound provider work even if an upstream returns an endless sequence of full pages.
    private static final int MAX_EMAIL_PAGES = 10;
    private final RestClient github;
    private final DefaultOAuth2UserService otherProviders = new DefaultOAuth2UserService();

    public GitHubOAuthUserServiceImpl(@Qualifier("githubOAuthRestClient") RestClient github) {
        this.github = github;
    }

    @Override
    public OAuth2User loadUser(OAuth2UserRequest request) {
        if (!"github".equals(request.getClientRegistration().getRegistrationId())) {
            return otherProviders.loadUser(request);
        }
        // GitHub returns comma-delimited scopes; Spring's default converter splits on spaces.
        var scopes = request.getAccessToken().getScopes().stream()
                .flatMap(scope -> Arrays.stream(scope.split("[,\\s]+")))
                .collect(Collectors.toSet());
        if (!(scopes.contains("user")
                || scopes.contains("read:user") && scopes.contains("user:email"))) {
            throw rejected("OAUTH_PROVIDER_SCOPE_MISSING");
        }
        try {
            String token = request.getAccessToken().getTokenValue();
            var profile =
                    github.get()
                            .uri("https://api.github.com/user")
                            .headers(h -> h.setBearerAuth(token))
                            .retrieve()
                            .body(PROFILE);
            Object id = profile == null ? null : profile.get("id");
            if (!(id instanceof Number) || !id.toString().matches("[1-9][0-9]{0,254}")) {
                throw rejected("OAUTH_PROVIDER_PROFILE_INVALID");
            }
            var attributes = new HashMap<String, Object>();
            attributes.put("id", id.toString());
            attributes.put("email_verified", false);
            String email = primaryVerifiedEmail(token);
            if (email != null) {
                attributes.put("email", email);
                attributes.put("email_verified", true);
            }
            // An established external subject can log in without a current verified email.
            // Creation policy remains in ExternalIdentityService; no username/email auto-link.
            return new DefaultOAuth2User(
                    Set.of(new SimpleGrantedAuthority("OAUTH2_USER")), attributes, "id");
        } catch (OAuth2AuthenticationException rejected) {
            throw rejected;
        } catch (RuntimeException unavailable) {
            // Drop upstream bodies/headers and the original exception: they may contain secrets.
            throw rejected("OAUTH_PROVIDER_UNAVAILABLE");
        }
    }

    private String primaryVerifiedEmail(String token) {
        for (int page = 1; page <= MAX_EMAIL_PAGES; page++) {
            var rows =
                    github.get()
                            .uri("https://api.github.com/user/emails?per_page=100&page=" + page)
                            .headers(h -> h.setBearerAuth(token))
                            .retrieve()
                            .body(EMAILS);
            if (rows == null) throw rejected("OAUTH_PROVIDER_PROFILE_INVALID");
            for (var row : rows) {
                if (Boolean.TRUE.equals(row.get("primary"))) {
                    return Boolean.TRUE.equals(row.get("verified"))
                                    && row.get("email") instanceof String value
                            ? value
                            : null;
                }
            }
            if (rows.size() < 100) return null;
        }
        throw rejected("OAUTH_PROVIDER_UNAVAILABLE");
    }

    private static OAuth2AuthenticationException rejected(String code) {
        return new OAuth2AuthenticationException(
                new OAuth2Error(code), "GitHub identity could not be verified");
    }
}
