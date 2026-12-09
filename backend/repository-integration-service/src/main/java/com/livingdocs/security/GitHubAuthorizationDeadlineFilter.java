package com.livingdocs.security;

import com.livingdocs.exception.GitHubAuthorizationProblems;
import com.livingdocs.model.GitHubAuthorizationError;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.Objects;
import java.util.function.Function;
import org.springframework.web.filter.OncePerRequestFilter;

public final class GitHubAuthorizationDeadlineFilter extends OncePerRequestFilter {
    private static final String ATTRIBUTE = GitHubAuthorizationDeadlineFilter.class.getName() + ".deadline";
    private final Function<HttpServletRequest, Duration> budgetResolver;
    private final TimeoutWriter timeoutWriter;

    @FunctionalInterface
    public interface TimeoutWriter {
        void write(HttpServletRequest request, HttpServletResponse response) throws IOException;
    }

    public GitHubAuthorizationDeadlineFilter(GitHubAuthorizationProblems problems) {
        this(Duration.ofSeconds(8), (req, res) -> problems.write(GitHubAuthorizationError.AUTHORIZATION_CONTEXT_UNAVAILABLE, req, res));
    }

    public GitHubAuthorizationDeadlineFilter(Duration budget, TimeoutWriter timeoutWriter) {
        this(req -> budget, timeoutWriter);
    }

    public GitHubAuthorizationDeadlineFilter(Function<HttpServletRequest, Duration> budgetResolver, TimeoutWriter timeoutWriter) {
        this.budgetResolver = Objects.requireNonNull(budgetResolver, "budgetResolver");
        this.timeoutWriter = Objects.requireNonNull(timeoutWriter, "timeoutWriter");
    }

    @Override protected boolean shouldNotFilterAsyncDispatch() { return false; }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!(request.getAttribute(ATTRIBUTE) instanceof Long)) {
            Duration effective = normalizeBudget(budgetResolver.apply(request));
            request.setAttribute(ATTRIBUTE, System.nanoTime() + effective.toNanos());
        }
        if (System.nanoTime() >= deadline(request)) { timeoutWriter.write(request, response); return; }
        chain.doFilter(request, response);
    }

    private static Duration normalizeBudget(Duration budget) {
        return (budget == null || budget.isZero() || budget.isNegative()) ? Duration.ofSeconds(8) : budget;
    }
    public static long deadline(HttpServletRequest request) {
        return request.getAttribute(ATTRIBUTE) instanceof Long deadline ? deadline : System.nanoTime() + Duration.ofSeconds(8).toNanos();
    }
}
