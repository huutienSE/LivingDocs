package com.livingdocs.document.exception;

public final class CollectionNameConflictException extends RuntimeException {
    public CollectionNameConflictException() {
        super("An active Collection already has that name in this workspace.");
    }
}
