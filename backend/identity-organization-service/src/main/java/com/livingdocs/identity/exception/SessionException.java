package com.livingdocs.identity.exception;

import org.springframework.http.HttpStatus;

public final class SessionException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    private final long retryAfterSeconds;

    private SessionException(HttpStatus status, String code, String detail, long retryAfterSeconds) {
        super(detail);
        this.status = status;
        this.code = code;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public static SessionException invalid() {
        return new SessionException(HttpStatus.UNAUTHORIZED, "SESSION_INVALID", "Session is unavailable", 0);
    }

    public static SessionException replayed() {
        return new SessionException(HttpStatus.UNAUTHORIZED, "SESSION_REPLAYED", "Session is unavailable", 0);
    }

    public static SessionException csrf() {
        return new SessionException(HttpStatus.FORBIDDEN, "SESSION_CSRF_INVALID", "Session request is forbidden", 0);
    }

    public static SessionException origin() {
        return new SessionException(HttpStatus.FORBIDDEN, "SESSION_ORIGIN_DENIED", "Session request is forbidden", 0);
    }

    public static SessionException limited(long retryAfterSeconds) {
        return new SessionException(HttpStatus.TOO_MANY_REQUESTS, "SESSION_RATE_LIMITED",
                "Too many refresh attempts", retryAfterSeconds);
    }

    public static SessionException unavailable() {
        return new SessionException(HttpStatus.SERVICE_UNAVAILABLE, "SESSION_SECURITY_UNAVAILABLE",
                "Session security is temporarily unavailable", 0);
    }

    public HttpStatus getStatus() { return status; }
    public String getCode() { return code; }
    public long getRetryAfterSeconds() { return retryAfterSeconds; }
}
