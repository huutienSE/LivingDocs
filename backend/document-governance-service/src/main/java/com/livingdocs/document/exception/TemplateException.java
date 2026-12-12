package com.livingdocs.document.exception;

import lombok.Getter;

@Getter
public class TemplateException extends RuntimeException {
    private final ReviewErrorCode code;

    public TemplateException(ReviewErrorCode code, String message) {
        super(message);
        this.code = code;
    }
}
