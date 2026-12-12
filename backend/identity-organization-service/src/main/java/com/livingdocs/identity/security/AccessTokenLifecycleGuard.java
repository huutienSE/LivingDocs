package com.livingdocs.identity.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.filter.OncePerRequestFilter;

/** Checks the lifecycle of signed user tokens. Scoped authority is still evaluated at the use case. */
public final class AccessTokenLifecycleGuard extends OncePerRequestFilter {
    private final JdbcTemplate jdbc;
    private final ProblemWriter problems;

    public AccessTokenLifecycleGuard(JdbcTemplate jdbc, ProblemWriter problems) {
        this.jdbc = jdbc;
        this.problems = problems;
    }

    public static long authnVersion(Jwt jwt) {
        Object claim = jwt.getClaims().get("authnVersion");
        if (claim == null) return 0;
        if (claim instanceof Long value && value >= 0) return value;
        if (claim instanceof Integer value && value >= 0) return value.longValue();
        return -1;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return switch (request.getServletPath().isEmpty() ? request.getRequestURI() : request.getServletPath()) {
            case "/api/v1/users/me/access-context", "/internal/v1/authorization/evaluate",
                 "/api/v1/auth/register", "/api/v1/auth/login", "/internal/v1/auth/service-tokens" -> true;
            default -> false;
        };
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var authenticated = SecurityContextHolder.getContext().getAuthentication();
        if (authenticated != null && authenticated.getPrincipal() instanceof Jwt jwt) {
            record Lifecycle(String status, long version) {}
            Lifecycle current;
            try {
                current = jdbc.query("SELECT status,authn_version FROM identity.identities WHERE identity_id=?",
                        (rs, row) -> new Lifecycle(rs.getString(1), rs.getLong(2)), UUID.fromString(jwt.getSubject()))
                        .stream().findFirst().orElse(null);
            } catch (DataAccessException ex) {
                problems.write(request, response, 503, "AUTHORITY_UNAVAILABLE");
                return;
            }
            if (current == null || !"ACTIVE".equals(current.status())) {
                problems.write(request, response, 403, "IDENTITY_INACTIVE");
                return;
            }
            if (current.version() != authnVersion(jwt)) {
                response.setHeader("WWW-Authenticate", "Bearer");
                problems.write(request, response, 401, "ACCESS_TOKEN_REVOKED");
                return;
            }
        }
        chain.doFilter(request, response);
    }

    @FunctionalInterface
    public interface ProblemWriter {
        void write(HttpServletRequest request, HttpServletResponse response, int status, String code)
                throws IOException;
    }
}
