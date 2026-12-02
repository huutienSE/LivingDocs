package com.livingdocs.document.model;

public enum DraftSourceTargetKind {
    TRACKED_BRANCH, PR;

    public boolean accepts(String ref) {
        if (ref == null || ref.length() > 255) {
            return false;
        }
        if (this == PR) {
            return ref.matches("[1-9][0-9]{0,9}") && Long.parseLong(ref) <= Integer.MAX_VALUE;
        }
        if (!ref.startsWith("refs/heads/") || ref.contains("..") || ref.contains("@{") || ref.endsWith(".")
                || ref.codePoints().anyMatch(cp -> cp <= 32 || cp == 127 || "~^:?*[\\".indexOf(cp) >= 0)) {
            return false;
        }
        for (String part : ref.split("/", -1)) {
            if (part.isEmpty() || part.startsWith(".") || part.endsWith(".lock")) {
                return false;
            }
        }
        return true;
    }
}
