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

    public static OAuthException invalid() {
        return new OAuthException(HttpStatus.BAD_REQUEST, "OAUTH_REQUEST_INVALID");
    }

    public static OAuthException conflict() {
        return new OAuthException(HttpStatus.CONFLICT, "OAUTH_ACCOUNT_CONFLICT");
    }
}
