package com.livingdocs.document.security;

import com.livingdocs.document.model.*;
import com.livingdocs.document.exception.*;
import java.util.List;

/** STAFF_SCOPE, using a single effective workspace grant from S01 API-038. */
public final class ReviewCommentWritePolicy {
    private ReviewCommentWritePolicy() { }
    public static List<S01AccessContext.Grant> grants(S01AccessContext actor) {
        return actor.grants().stream().filter(g -> g.roles().contains("STAFF")
                && g.permissions().contains("DOCUMENT_STAFF_REVIEW")).toList();
    }
    public static void requireReview(DocumentVersion version) {
        if (version.state() != DocumentState.IN_REVIEW || version.reviewStage() != ReviewStage.STAFF_REVIEW)
            throw new InvalidReviewTransitionException();
    }
}
