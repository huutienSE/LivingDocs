package com.livingdocs.document.controller;

import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.TemplateException;
import java.util.UUID;
import java.util.regex.Pattern;

public final class TemplateEtags {
    private static final Pattern ETAG = Pattern.compile("\"([0-9a-fA-F-]{36}):version-([1-9][0-9]*)\"");

    private TemplateEtags() {}

    public static String format(UUID templateId, int versionNo) {
        if (templateId == null || versionNo < 1) {
            throw new IllegalArgumentException("Template ID and positive versionNo are required.");
        }
        return "\"" + templateId + ":version-" + versionNo + "\"";
    }

    public static int require(UUID templateId, String header) {
        if (header == null || header.isBlank()) {
            throw new TemplateException(ReviewErrorCode.PRECONDITION_REQUIRED, "If-Match is required.");
        }
        var match = ETAG.matcher(header.trim());
        if (!match.matches()) {
            throw new TemplateException(ReviewErrorCode.INVALID_IF_MATCH,
                    "Use the exact strong ETag returned for this template.");
        }
        try {
            if (!UUID.fromString(match.group(1)).equals(templateId)) {
                throw new TemplateException(ReviewErrorCode.REVISION_CONFLICT,
                        "If-Match ETag does not match the target template.");
            }
            return Integer.parseInt(match.group(2));
        } catch (IllegalArgumentException ex) {
            throw new TemplateException(ReviewErrorCode.INVALID_IF_MATCH, "Invalid template ETag.");
        }
    }
}
