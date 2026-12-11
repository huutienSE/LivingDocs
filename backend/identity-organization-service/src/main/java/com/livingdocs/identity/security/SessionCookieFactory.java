package com.livingdocs.identity.security;

import com.livingdocs.identity.service.SessionLifecycleService.BrowserSession;
import com.livingdocs.identity.service.SessionLifecycleService.RefreshedSession;
import java.time.Duration;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

@Component
public class SessionCookieFactory {
    private final boolean secure;

    public SessionCookieFactory(@Value("${livingdocs.security.session.cookie-secure:true}") boolean secure,
            @Value("${livingdocs.security.session.allowed-origins:}") String allowedOrigins) {
        if (!secure && !allowedOrigins.matches("(http://localhost:3000|http://127\\.0\\.0\\.1:8080)(,(http://localhost:3000|http://127\\.0\\.0\\.1:8080))*")) {
            throw new IllegalStateException("Insecure session cookies are allowed only for local development origins");
        }
        this.secure = secure;
    }

    public List<String> issued(BrowserSession session) {
        return List.of(refresh(session.refreshToken(), session.maxAgeSeconds()),
                csrf(session.csrfToken(), session.maxAgeSeconds()));
    }

    public String rotated(RefreshedSession session) {
        return refresh(session.refreshToken(), session.maxAgeSeconds());
    }

    public List<String> cleared() {
        return List.of(refresh("", 0), csrf("", 0));
    }

    private String refresh(String value, long seconds) {
        return ResponseCookie.from("ld_refresh", value).httpOnly(true).secure(secure)
                .sameSite("Strict").path("/api/v1/auth").maxAge(Duration.ofSeconds(seconds)).build().toString();
    }

    private String csrf(String value, long seconds) {
        return ResponseCookie.from("ld_csrf", value).httpOnly(false).secure(secure)
                .sameSite("Strict").path("/").maxAge(Duration.ofSeconds(seconds)).build().toString();
    }
}
