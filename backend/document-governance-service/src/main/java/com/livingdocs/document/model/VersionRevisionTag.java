package com.livingdocs.document.model;

import java.util.UUID;

/** Canonical strong version tag shared by HTTP responses and persisted command receipts. */
public final class VersionRevisionTag {
    private VersionRevisionTag() {}

    public static String format(UUID versionId, long revision) {
        return "\"" + versionId + ":revision-" + revision + "\"";
    }
}
