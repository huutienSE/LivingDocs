package com.livingdocs.exception;

import com.livingdocs.model.RepositoryConnectionError;
import java.util.Objects;
import lombok.Getter;

/**
 * Typed webhook ingress validation/bounds/signature failure.
 * Extends IllegalArgumentException so legacy ingress callers/tests remain compatible.
 */
@Getter
public final class WebhookIngressException extends IllegalArgumentException {
    private final RepositoryConnectionError error;

    public WebhookIngressException(RepositoryConnectionError error, String message) {
        super(message);
        this.error = Objects.requireNonNull(error, "error required");
    }
}
