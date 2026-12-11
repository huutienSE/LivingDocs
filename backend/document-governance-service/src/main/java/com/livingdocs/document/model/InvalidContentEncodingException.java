package com.livingdocs.document.model;

public final class InvalidContentEncodingException extends IllegalArgumentException {
    public InvalidContentEncodingException() {
        super("Canonical content must contain valid Unicode");
    }
}
