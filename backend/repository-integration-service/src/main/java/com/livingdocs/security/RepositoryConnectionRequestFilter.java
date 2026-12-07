package com.livingdocs.security;

import com.livingdocs.client.GitHubAuthorizationIo;
import com.livingdocs.config.GitHubAuthorizationProperties;
import com.livingdocs.dto.request.GitHubAuthorizationQuery;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.exception.GitHubAuthorizationProblems;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.exception.RepositoryConnectionProblems;
import com.livingdocs.model.RepositoryConnectionError;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/** Pre-controller HTTP framing, path UUID, media-type and bounded JSON body guard for API-047. */
public final class RepositoryConnectionRequestFilter extends OncePerRequestFilter {

    private static final Pattern PATH_PATTERN = Pattern.compile("^/api/v1/workspaces/([^/]+)/repository-connections$");
    private final RepositoryConnectionProblems problems;
    private final GitHubAuthorizationProperties authConfig;
    private final GitHubAuthorizationBodyGuard bodyGuard;

    public RepositoryConnectionRequestFilter(RepositoryConnectionProblems problems,
                                             GitHubAuthorizationProblems authProblems,
                                             GitHubAuthorizationProperties authConfig,
                                             GitHubAuthorizationIo io) {
        this.problems = problems;
        this.authConfig = authConfig;
        this.bodyGuard = new GitHubAuthorizationBodyGuard(
                (error, req, res) -> problems.write(RepositoryConnectionError.fromAuthorizationError(error), req, res),
                io);
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !PATH_PATTERN.matcher(request.getRequestURI()).matches();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            if (!authConfig.isAllowLocalHttp() && !request.isSecure()) {
                fail(RepositoryConnectionError.USER_TOKEN_TRUST_UNAVAILABLE);
            }
            if (!"POST".equals(request.getMethod())) {
                fail(RepositoryConnectionError.METHOD_NOT_ALLOWED);
            }
            Matcher matcher = PATH_PATTERN.matcher(request.getRequestURI());
            if (!matcher.matches() || !matcher.group(1).matches(GitHubAuthorizationQuery.UUID_PATTERN)) {
                fail(RepositoryConnectionError.INVALID_REQUEST);
            }
            if ((request.getQueryString() != null && !request.getQueryString().isEmpty())
                    || !request.getParameterMap().isEmpty()) {
                fail(RepositoryConnectionError.INVALID_REQUEST);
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
            HttpServletRequest cached = bodyGuard.json(request, response);
            if (cached != null) {
                chain.doFilter(cached, response);
            }
        } catch (RepositoryConnectionException rejected) {
            problems.write(rejected.getError(), request, response);
        } catch (GitHubAuthorizationException rejected) {
            problems.write(RepositoryConnectionError.fromAuthorizationError(rejected.getError()), request, response);
        }
    }

    private static void fail(RepositoryConnectionError error) {
        throw new RepositoryConnectionException(error);
    }
}
