package com.livingdocs.document.model;

import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import java.util.Objects;
import java.util.regex.Pattern;

/** Transport-independent Manager decision input. Reason and reference are normalized here, not in the controller. */
public record ManagerDecisionCommand(ManagerDecision decision, String reason, String sourceEvidenceRef) {
    public static final int MAX_REASON_LENGTH = 2000;
    private static final Pattern EVIDENCE_REF = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");

    public ManagerDecisionCommand {
        Objects.requireNonNull(decision, "decision");
        reason = reason == null || reason.isBlank() ? null : reason.strip();
        if (reason != null && reason.length() > MAX_REASON_LENGTH) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Reason is too long.");
        }
        if (sourceEvidenceRef != null && !sourceEvidenceRef.isBlank()) {
            if (!EVIDENCE_REF.matcher(sourceEvidenceRef).matches()) {
                throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "sourceEvidenceRef has an invalid format.");
            }
        } else {
            sourceEvidenceRef = null;
        }
    }
}
