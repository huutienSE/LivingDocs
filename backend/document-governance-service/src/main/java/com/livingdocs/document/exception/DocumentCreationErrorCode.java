package com.livingdocs.document.exception;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;

/** Closed error taxonomy for API-100 document creation. */
@Getter
@RequiredArgsConstructor
public enum DocumentCreationErrorCode {
    INVALID_REQUEST(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid Request"),
    UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Unauthenticated"),
    DOCUMENT_CREATION_FORBIDDEN(HttpStatus.FORBIDDEN, "DOCUMENT_CREATION_FORBIDDEN", "Document Creation Forbidden"),
    COLLECTION_NOT_FOUND(HttpStatus.NOT_FOUND, "COLLECTION_NOT_FOUND", "Collection Not Found"),
    COLLECTION_NOT_ACTIVE(HttpStatus.CONFLICT, "COLLECTION_NOT_ACTIVE", "Collection Not Active"),
    IDEMPOTENCY_CONFLICT(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT", "Idempotency Conflict"),
    AUTHORIZATION_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "AUTHORIZATION_UNAVAILABLE", "Authorization Unavailable"),
    PERSISTENCE_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "PERSISTENCE_ERROR", "Persistence Error");

    private final HttpStatus status;
    private final String wireCode;
    private final String title;
}
