package com.livingdocs.identity.security;

import jakarta.servlet.http.*;

import java.io.IOException;
import java.util.UUID;

/** Filter failures do not pass through MVC ControllerAdvice. */
public final class OAuthAuthenticationHandlers {
    private OAuthAuthenticationHandlers() {}

    public static void problem(HttpServletRequest request, HttpServletResponse response, int status)
            throws IOException {
        problem(request, response, status, "OAUTH_REQUEST_INVALID");
    }

    public static void problem(
            HttpServletRequest request, HttpServletResponse response, int status, String code)
            throws IOException {
        String correlation = UUID.randomUUID().toString();
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("X-Correlation-ID", correlation);
        response.getWriter()
                .write(
                        "{\"type\":\"about:blank\",\"title\":\"OAuth rejected\",\"status\":"
                                + status
                                + ",\"code\":\""
                                + code
                                + "\",\"correlationId\":\""
                                + correlation
                                + "\"}");
    }
}
