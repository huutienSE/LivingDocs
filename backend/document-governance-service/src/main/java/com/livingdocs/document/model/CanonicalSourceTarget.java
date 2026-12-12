package com.livingdocs.document.model;

import com.livingdocs.document.exception.SourceEvidenceInsufficientException;

/** Shared API-097 and DocumentPublished wire representation. S02 keeps its own notation. */
public record CanonicalSourceTarget(String kind, String ref) {
    public static CanonicalSourceTarget from(DocumentVersion version) {
        String ref = version.sourceTargetRef();
        if ("PR".equals(version.sourceTargetKind()) && DraftSourceTargetKind.PR.accepts(ref)) {
            return new CanonicalSourceTarget("PULL_REQUEST", "refs/pull/" + ref + "/head");
        }
        if ("TRACKED_BRANCH".equals(version.sourceTargetKind()) && ref != null) {
            if (!ref.startsWith("refs/")) ref = "refs/heads/" + ref;
            if (DraftSourceTargetKind.TRACKED_BRANCH.accepts(ref) && !ref.contains("]")) {
                return new CanonicalSourceTarget("TRACKED_BRANCH", ref);
            }
        }
        throw new SourceEvidenceInsufficientException();
    }
}
