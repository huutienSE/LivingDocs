package com.livingdocs.document.security;

import com.livingdocs.document.exception.StaffEditException;
import com.livingdocs.document.model.DocumentVersion;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Enforces No Self Final Approval across version initiation, creator attribution,
 * and every persisted content_revisions editor (draft author + Staff minor edits).
 */
@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class ManagerEligibilityGuard {
    private final FinalApprovalEditorGuard editorGuard;

    public void requireEligible(DocumentVersion version, UUID actorId) {
        if (actorId == null) {
            throw StaffEditException.selfApproval();
        }
        if (actorId.equals(version.initiatedByIdentityId())) {
            throw StaffEditException.selfApproval();
        }
        if (matchesActorRef(version.creatorActorRef(), actorId)) {
            throw StaffEditException.selfApproval();
        }
        editorGuard.requireNotEditor(version.tenantId(), version.id(), actorId);
    }

    private static boolean matchesActorRef(String creatorActorRef, UUID actorId) {
        if (creatorActorRef == null) {
            return false;
        }
        String normalized = creatorActorRef.trim();
        if (normalized.isEmpty()) {
            return false;
        }
        try {
            return UUID.fromString(normalized).equals(actorId);
        } catch (IllegalArgumentException notUuid) {
            return false;
        }
    }
}
