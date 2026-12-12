package com.livingdocs.security;

import com.livingdocs.config.GitHubAuthorizationProperties;
import com.livingdocs.dto.request.GitHubAuthorizationQuery;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.exception.RepositoryConnectionProblems;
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

/** Pre-controller HTTP framing, path UUID/PR validation, Accept, and query allowlist guard for API-053/054/055. */
public final class RepositorySourceBrowserRequestFilter extends OncePerRequestFilter {

    private static final Pattern PR_LIST = Pattern.compile("^/api/v1/repositories/([^/]+)/pull-requests$");
    private static final Pattern PR_DETAIL = Pattern.compile("^/api/v1/repositories/([^/]+)/pull-requests/([^/]+)$");
    private static final Pattern COMMITS = Pattern.compile("^/api/v1/repositories/([^/]+)/commits$");

    private static final Set<String> PR_LIST_PARAMS = Set.of("state", "page", "size");
    private static final Set<String> PR_DETAIL_PARAMS = Set.of("includeFiles");
    private static final Set<String> COMMITS_PARAMS = Set.of("ref", "sha", "includeFiles", "page", "size");

    private final RepositoryConnectionProblems problems;
    private final GitHubAuthorizationProperties authConfig;

    public RepositorySourceBrowserRequestFilter(
            RepositoryConnectionProblems problems,
            GitHubAuthorizationProperties authConfig) {
        this.problems = problems;
        this.authConfig = authConfig;
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return false;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return !PR_LIST.matcher(uri).matches()
                && !PR_DETAIL.matcher(uri).matches()
                && !COMMITS.matcher(uri).matches();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            if (!authConfig.isAllowLocalHttp() && !request.isSecure()) {
                fail(RepositoryConnectionError.USER_TOKEN_TRUST_UNAVAILABLE);
            }
            if (!"GET".equals(request.getMethod())) {
                fail(RepositoryConnectionError.METHOD_NOT_ALLOWED);
            }
            String uri = request.getRequestURI();
            Set<String> allowedParams = validatePathAndAllowedParams(uri);
            validateAccept(request);
            validateQueryParameters(request, allowedParams);
            chain.doFilter(request, response);
        } catch (RepositoryConnectionException rejected) {
            problems.write(rejected.getError(), request, response);
        }
    }

    private static Set<String> validatePathAndAllowedParams(String uri) {
        Matcher prList = PR_LIST.matcher(uri);
        if (prList.matches()) {
            requireUuid(prList.group(1));
            return PR_LIST_PARAMS;
        }
        Matcher prDetail = PR_DETAIL.matcher(uri);
        if (prDetail.matches()) {
            requireUuid(prDetail.group(1));
            if (!prDetail.group(2).matches("^[1-9][0-9]{0,9}$")) {
                fail(RepositoryConnectionError.INVALID_REQUEST);
            }
            return PR_DETAIL_PARAMS;
        }
        Matcher commits = COMMITS.matcher(uri);
        if (commits.matches()) {
            requireUuid(commits.group(1));
            return COMMITS_PARAMS;
        }
        fail(RepositoryConnectionError.INVALID_REQUEST);
        return Set.of();
    }

    private static void requireUuid(String raw) {
        if (raw == null || !raw.matches(GitHubAuthorizationQuery.UUID_PATTERN)) {
            fail(RepositoryConnectionError.INVALID_REQUEST);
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

    private static void validateQueryParameters(HttpServletRequest request, Set<String> allowed) {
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
                if (!allowed.contains(key) || pair.length < 2 || pair[1].isEmpty() || !seenKeys.add(key)) {
                    fail(RepositoryConnectionError.INVALID_REQUEST);
                }
            }
        }
        for (Map.Entry<String, String[]> entry : request.getParameterMap().entrySet()) {
            String key = entry.getKey();
            String[] values = entry.getValue();
            if (!allowed.contains(key) || values == null || values.length != 1 || values[0].isEmpty()) {
                fail(RepositoryConnectionError.INVALID_REQUEST);
            }
        }
    }

    private static void fail(RepositoryConnectionError error) {
        throw new RepositoryConnectionException(error);
    }
}
