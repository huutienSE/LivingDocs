package com.livingdocs.document.exception;

import lombok.Getter;

/** Domain/transport exception specific to API-100 document creation. */
@Getter
public final class DocumentCreationException extends RuntimeException {
    private final DocumentCreationErrorCode errorCode;

    public DocumentCreationException(DocumentCreationErrorCode errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public static DocumentCreationException invalidRequest(String message) {
        return new DocumentCreationException(DocumentCreationErrorCode.INVALID_REQUEST, message);
    }

    public static DocumentCreationException unauthenticated() {
        return new DocumentCreationException(
                DocumentCreationErrorCode.UNAUTHENTICATED, "Valid authentication credentials are required.");
    }

    public static DocumentCreationException forbidden() {
        return new DocumentCreationException(
                DocumentCreationErrorCode.DOCUMENT_CREATION_FORBIDDEN,
                "Developer author permission in the repository and workspace scope is required.");
    }

    public static DocumentCreationException collectionNotFound() {
        return new DocumentCreationException(
                DocumentCreationErrorCode.COLLECTION_NOT_FOUND,
                "Collection was not found in the target workspace.");
    }

    public static DocumentCreationException collectionNotActive() {
        return new DocumentCreationException(
                DocumentCreationErrorCode.COLLECTION_NOT_ACTIVE,
                "Collection is not active and cannot accept new documents.");
    }

    public static DocumentCreationException idempotencyConflict() {
        return new DocumentCreationException(
                DocumentCreationErrorCode.IDEMPOTENCY_CONFLICT,
                "Idempotency-Key was already used with a different document creation payload.");
    }

    public static DocumentCreationException authorizationUnavailable() {
        return new DocumentCreationException(
                DocumentCreationErrorCode.AUTHORIZATION_UNAVAILABLE,
                "Current S01 authorization could not be verified.");
    }

    public static DocumentCreationException persistenceError(String message) {
        return new DocumentCreationException(DocumentCreationErrorCode.PERSISTENCE_ERROR, message);
    }
}
