package com.livingdocs.identity.security;

import com.livingdocs.identity.exception.SessionException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class SessionRequestGuard {
    private final Set<String> allowedOrigins;

    public SessionRequestGuard(@Value("${livingdocs.security.session.allowed-origins:}") String origins) {
        allowedOrigins = Arrays.stream(origins.split(","))
                .map(String::trim).filter(value -> !value.isEmpty()).collect(Collectors.toUnmodifiableSet());
        if (allowedOrigins.isEmpty() || allowedOrigins.stream().anyMatch(value -> !value.startsWith("https://")
                && !value.equals("http://localhost:3000") && !value.equals("http://127.0.0.1:8080"))) {
            throw new IllegalStateException("Configure exact trusted session origins before starting S01");
        }
    }

    /** Legacy non-browser callers receive a JWT only; the literal Origin null is rejected. */
    public boolean browserLogin(String origin) {
        if (origin == null) {
            return false;
        }
        requireOrigin(origin);
        return true;
    }

    public void requireOrigin(String origin) {
        if (origin == null || !allowedOrigins.contains(origin)) {
            throw SessionException.origin();
        }
    }

    public void requireCsrf(String cookie, String header) {
        if (cookie == null || header == null || cookie.length() != 43 || header.length() != 43
                || !MessageDigest.isEqual(cookie.getBytes(StandardCharsets.US_ASCII),
                        header.getBytes(StandardCharsets.US_ASCII))) {
            throw SessionException.csrf();
        }
    }
}
