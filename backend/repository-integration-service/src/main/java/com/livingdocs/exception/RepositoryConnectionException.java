package com.livingdocs.exception;

import com.livingdocs.model.RepositoryConnectionError;
import java.util.Objects;
import lombok.Getter;

/** Typed business/dependency failure for API-047; never exposes raw upstream payloads or secrets. */
@Getter
public class RepositoryConnectionException extends RuntimeException {
    private final RepositoryConnectionError error;

    public RepositoryConnectionException(RepositoryConnectionError error) {
        super(Objects.requireNonNull(error, "error").name());
        this.error = error;
    }
}
