package com.livingdocs.document.model;

import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** Preconditions for the approval-assignment (API-126) and controlled-export (API-128) chain steps. */
@Component
public class GovernanceChainPolicy {
    private static final Pattern BRANCH = Pattern.compile("^[A-Za-z0-9._/-]{1,255}$");

    /** API-126: only while Manager approval is pending (before API-124 final decision). */
    public void requireApprovalAssignable(DocumentVersion version, UUID actorIdentityId, UUID assigneeIdentityId) {
        if (version.state() != DocumentState.IN_REVIEW || version.reviewStage() != ReviewStage.MANAGER_APPROVAL) {
            throw new ReviewRequestException(ReviewErrorCode.STATE_TRANSITION_FORBIDDEN,
                    "Approval can be assigned only while Manager approval is pending.");
        }
        if (assigneeIdentityId == null) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "An assignee is required.");
        }
        if (assigneeIdentityId.equals(actorIdentityId)) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST,
                    "Approval cannot be assigned to the acting Manager.");
        }
    }

    /** API-128: only after API-124 approval and API-127 publish have moved the version to PUBLISHED. */
    public void requireExportable(DocumentVersion version) {
        if (version.state() != DocumentState.PUBLISHED) {
            throw new ReviewRequestException(ReviewErrorCode.STATE_TRANSITION_FORBIDDEN,
                    "Only published document versions can be exported.");
        }
        if (version.repositoryConnectionId() == null) {
            throw new ReviewRequestException(ReviewErrorCode.DOCUMENT_SOURCE_REQUIRED,
                    "Export requires a connected repository.");
        }
    }

    public static boolean isValidBranch(String branch) {
        return branch != null && BRANCH.matcher(branch).matches() && !branch.contains("..");
    }

    /** SHA-256 over version and target; the same Idempotency-Key with a different payload is a conflict. */
    public static String fingerprint(UUID versionId, String targetBranch) {
        try {
            var digest = MessageDigest.getInstance("SHA-256")
                    .digest((versionId + "|" + targetBranch).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by the JDK", e);
        }
    }
}
