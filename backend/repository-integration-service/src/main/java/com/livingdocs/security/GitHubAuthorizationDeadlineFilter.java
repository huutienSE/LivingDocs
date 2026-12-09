package com.livingdocs.security;

import com.livingdocs.exception.GitHubAuthorizationProblems;
import com.livingdocs.model.GitHubAuthorizationError;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import org.springframework.web.filter.OncePerRequestFilter;

public final class GitHubAuthorizationDeadlineFilter extends OncePerRequestFilter {
    private static final String ATTRIBUTE = GitHubAuthorizationDeadlineFilter.class.getName() + ".deadline";
    private final Duration budget;
    private final TimeoutWriter timeoutWriter;

    @FunctionalInterface
    public interface TimeoutWriter {
        void write(HttpServletRequest request, HttpServletResponse response) throws IOException;
    }

    public GitHubAuthorizationDeadlineFilter(GitHubAuthorizationProblems problems) {
        this(Duration.ofSeconds(8), (req, res) -> problems.write(GitHubAuthorizationError.AUTHORIZATION_CONTEXT_UNAVAILABLE, req, res));
    }

    public GitHubAuthorizationDeadlineFilter(Duration budget, TimeoutWriter timeoutWriter) {
        this.budget = (budget == null || budget.isZero() || budget.isNegative()) ? Duration.ofSeconds(8) : budget;
        this.timeoutWriter = timeoutWriter;
    }

    @Override protected boolean shouldNotFilterAsyncDispatch() { return false; }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!(request.getAttribute(ATTRIBUTE) instanceof Long)) request.setAttribute(ATTRIBUTE, System.nanoTime() + budget.toNanos());
        if (System.nanoTime() >= deadline(request)) { timeoutWriter.write(request, response); return; }
        chain.doFilter(request, response);
    }
    public static long deadline(HttpServletRequest request) {
        return request.getAttribute(ATTRIBUTE) instanceof Long deadline ? deadline : System.nanoTime() + Duration.ofSeconds(8).toNanos();
    }
}
