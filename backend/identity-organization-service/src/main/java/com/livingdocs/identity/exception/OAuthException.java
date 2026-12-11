package com.livingdocs.identity.exception;

import org.springframework.http.HttpStatus;

public class OAuthException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public OAuthException(HttpStatus status, String code) {
        super("OAuth operation could not be completed");
        this.status = status;
        this.code = code;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }

    public static OAuthException failure(String code) {
        return switch (code) {
            case "OAUTH_CONSENT_DENIED",
                    "OAUTH_EMAIL_UNVERIFIED",
                    "OAUTH_PROVIDER_SCOPE_MISSING",
                    "OAUTH_PROVIDER_PROFILE_INVALID" ->
                    new OAuthException(HttpStatus.BAD_REQUEST, code);
            case "OAUTH_PROVIDER_UNAVAILABLE" ->
                    new OAuthException(HttpStatus.SERVICE_UNAVAILABLE, code);
            default -> invalid();
        };
    }

    public static OAuthException invalid() {
        return new OAuthException(HttpStatus.BAD_REQUEST, "OAUTH_REQUEST_INVALID");
    }

    public static OAuthException conflict() {
        return new OAuthException(HttpStatus.CONFLICT, "OAUTH_ACCOUNT_CONFLICT");
    }
}
