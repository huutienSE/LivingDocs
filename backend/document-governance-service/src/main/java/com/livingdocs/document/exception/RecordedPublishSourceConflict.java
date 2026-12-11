package com.livingdocs.document.exception;

import java.util.UUID;
import lombok.Getter;

/** Result of a committed T-DOC-10 transition, including the original response identity. */
@Getter
public final class RecordedPublishSourceConflict extends ReviewException {
    private final UUID occurrenceId;
    private final String correlationId;

    public RecordedPublishSourceConflict(UUID occurrenceId, String correlationId, String detail) {
        super(ReviewErrorCode.SOURCE_CHANGED_REVALIDATION_REQUIRED, detail);
        this.occurrenceId = occurrenceId;
        this.correlationId = correlationId;
    }
}
