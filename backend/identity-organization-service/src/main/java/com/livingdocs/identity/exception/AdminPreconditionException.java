package com.livingdocs.identity.exception;

public class AdminPreconditionException extends RuntimeException {
    public AdminPreconditionException() {
        super("Role set version does not match");
    }
}
