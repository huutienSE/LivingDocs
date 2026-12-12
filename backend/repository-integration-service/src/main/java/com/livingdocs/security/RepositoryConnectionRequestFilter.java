package com.livingdocs.security;

import com.livingdocs.client.GitHubAuthorizationIo;
import com.livingdocs.config.GitHubAuthorizationProperties;
import com.livingdocs.dto.request.GitHubAuthorizationQuery;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.exception.RepositoryConnectionProblems;
import com.livingdocs.model.GitHubAuthorizationError;
import com.livingdocs.model.RepositoryConnectionError;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/** Pre-controller HTTP framing, path UUID, query parameter, media-type and bounded JSON body guard for API-047 & API-048. */
public final class RepositoryConnectionRequestFilter extends OncePerRequestFilter {

    private static final Pattern PATH_PATTERN = Pattern.compile("^/api/v1/workspaces/([^/]+)/repository-connections$");
    private static final Pattern DETAIL_PATH_PATTERN = Pattern.compile("^/api/v1/repositories/([^/]+)/connection$");
    private static final Pattern TRACKED_PATH_PATTERN = Pattern.compile("^/api/v1/repositories/([^/]+)/tracked-branches$");
    private static final Pattern DISCONNECT_PATH_PATTERN = Pattern.compile("^/api/v1/repositories/([^/]+)/disconnections$");
    private static final Pattern REAUTHORIZE_PATH_PATTERN = Pattern.compile("^/api/v1/repositories/([^/]+)/reauthorizations$");
    private static final Set<String> ALLOWED_GET_QUERY_PARAMS = Set.of("page", "size");
    private final RepositoryConnectionProblems problems;
    private final GitHubAuthorizationProperties authConfig;
    private final GitHubAuthorizationBodyGuard bodyGuard;

    public RepositoryConnectionRequestFilter(RepositoryConnectionProblems problems,
                                             GitHubAuthorizationProperties authConfig,
                                             GitHubAuthorizationIo io) {
        this.problems = problems;
        this.authConfig = authConfig;
        this.bodyGuard = new GitHubAuthorizationBodyGuard(
                (error, req, res) -> problems.write(
                        mapFilterAuthorizationError(error, req.getRequestURI().endsWith("/disconnections")),
                        req,
                        res),
                io);
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return !PATH_PATTERN.matcher(uri).matches()
                && !DETAIL_PATH_PATTERN.matcher(uri).matches()
                && !TRACKED_PATH_PATTERN.matcher(uri).matches()
                && !DISCONNECT_PATH_PATTERN.matcher(uri).matches()
                && !REAUTHORIZE_PATH_PATTERN.matcher(uri).matches();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            if (!authConfig.isAllowLocalHttp() && !request.isSecure()) {
                fail(RepositoryConnectionError.USER_TOKEN_TRUST_UNAVAILABLE);
            }
            String method = request.getMethod();
            String uri = request.getRequestURI();
            boolean detail = DETAIL_PATH_PATTERN.matcher(uri).matches();
            boolean tracked = TRACKED_PATH_PATTERN.matcher(uri).matches();
            boolean disconnect = DISCONNECT_PATH_PATTERN.matcher(uri).matches();
            boolean reauthorize = REAUTHORIZE_PATH_PATTERN.matcher(uri).matches();
            if (detail) {
                if (!"GET".equals(method)) {
                    fail(RepositoryConnectionError.METHOD_NOT_ALLOWED);
                }
            } else if (disconnect || reauthorize) {
                if (!"POST".equals(method)) {
                    fail(RepositoryConnectionError.METHOD_NOT_ALLOWED);
                }
            } else if (!"GET".equals(method) && !(tracked ? "PUT" : "POST").equals(method)) {
                fail(RepositoryConnectionError.METHOD_NOT_ALLOWED);
            }
            Matcher matcher = (detail ? DETAIL_PATH_PATTERN
                    : tracked ? TRACKED_PATH_PATTERN
                    : disconnect ? DISCONNECT_PATH_PATTERN
                    : reauthorize ? REAUTHORIZE_PATH_PATTERN
                    : PATH_PATTERN).matcher(uri);
            if (!matcher.matches() || !matcher.group(1).matches(GitHubAuthorizationQuery.UUID_PATTERN)) {
                fail(RepositoryConnectionError.INVALID_REQUEST);
            }

            if ("GET".equals(method)) {
                validateAccept(request);
                if ((tracked || detail) && request.getQueryString() != null) {
                    fail(RepositoryConnectionError.INVALID_REQUEST);
                }
                if (!tracked && !detail) validateGetQueryParameters(request);
                chain.doFilter(request, response);
                return;
            }

            if ((request.getQueryString() != null && !request.getQueryString().isEmpty())
                    || !request.getParameterMap().isEmpty()) {
                fail(RepositoryConnectionError.INVALID_REQUEST);
            }
            validateAccept(request);
            if (disconnect && request.getContentType() == null) {
                if (request.getContentLengthLong() > 0) {
                    fail(RepositoryConnectionError.UNSUPPORTED_MEDIA_TYPE);
                    return;
                }
                if (bodyGuard.ready(request, response)) {
                    chain.doFilter(request, response);
                }
                return;
            }
            MediaType contentType;
            try {
                contentType = request.getContentType() == null ? null : MediaType.parseMediaType(request.getContentType());
            } catch (IllegalArgumentException malformed) {
                fail(RepositoryConnectionError.UNSUPPORTED_MEDIA_TYPE);
                return;
            }
            if (contentType == null || !MediaType.APPLICATION_JSON.isCompatibleWith(contentType)) {
                fail(RepositoryConnectionError.UNSUPPORTED_MEDIA_TYPE);
            }
            HttpServletRequest cached = bodyGuard.json(request, response);
            if (cached != null) {
                chain.doFilter(cached, response);
            }
        } catch (RepositoryConnectionException rejected) {
            problems.write(rejected.getError(), request, response);
        } catch (GitHubAuthorizationException rejected) {
            problems.write(
                    mapFilterAuthorizationError(rejected.getError(), request.getRequestURI().endsWith("/disconnections")),
                    request,
                    response);
        }
    }

    private static void validateAccept(HttpServletRequest request) {
        String accept = request.getHeader("Accept");
        if (accept != null) {
            List<MediaType> accepted;
            try {
                accepted = MediaType.parseMediaTypes(accept);
            } catch (IllegalArgumentException malformed) {
                fail(RepositoryConnectionError.NOT_ACCEPTABLE);
                return;
            }
            if (accepted.stream().noneMatch(t -> t.getQualityValue() > 0 && t.isCompatibleWith(MediaType.APPLICATION_JSON))) {
                fail(RepositoryConnectionError.NOT_ACCEPTABLE);
            }
        }
    }

    private static void validateGetQueryParameters(HttpServletRequest request) {
        String rawQuery = request.getQueryString();
        if (rawQuery != null) {
            if (rawQuery.isEmpty()) {
                fail(RepositoryConnectionError.INVALID_REQUEST);
            }
            Set<String> seenKeys = new HashSet<>();
            for (String segment : rawQuery.split("&", -1)) {
                if (segment.isEmpty()) {
                    fail(RepositoryConnectionError.INVALID_REQUEST);
                }
                String[] pair = segment.split("=", 2);
                String key = pair[0];
                if (!ALLOWED_GET_QUERY_PARAMS.contains(key) || pair.length < 2 || pair[1].isEmpty() || !seenKeys.add(key)) {
                    fail(RepositoryConnectionError.INVALID_REQUEST);
                }
            }
        }
        for (Map.Entry<String, String[]> entry : request.getParameterMap().entrySet()) {
            String key = entry.getKey();
            String[] values = entry.getValue();
            if (!ALLOWED_GET_QUERY_PARAMS.contains(key) || values == null || values.length != 1 || values[0].isEmpty()) {
                fail(RepositoryConnectionError.INVALID_REQUEST);
            }
        }
    }

    private static void fail(RepositoryConnectionError error) {
        throw new RepositoryConnectionException(error);
    }

    private static RepositoryConnectionError mapFilterAuthorizationError(
            GitHubAuthorizationError error, boolean disconnectEndpoint) {
        if (disconnectEndpoint && error == GitHubAuthorizationError.AUTHORIZATION_CONTEXT_UNAVAILABLE) {
            return RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE;
        }
        return RepositoryConnectionError.fromAuthorizationError(error);
    }
}
