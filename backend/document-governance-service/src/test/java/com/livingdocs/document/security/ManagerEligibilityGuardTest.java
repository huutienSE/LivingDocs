package com.livingdocs.document.security;

import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.StaffEditException;
import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.ReviewStage;
import com.livingdocs.document.repository.DocumentContentRevisionJpaRepository;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ManagerEligibilityGuardTest {
    private final DocumentContentRevisionJpaRepository revisions = mock(DocumentContentRevisionJpaRepository.class);
    private final FinalApprovalEditorGuard editorGuard = new FinalApprovalEditorGuard(revisions);
    private final ManagerEligibilityGuard guard = new ManagerEligibilityGuard(editorGuard);

    private DocumentVersion versionWith(String creatorActorRef, UUID initiatedByIdentityId) {
        return new DocumentVersion(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), UUID.randomUUID(), "a".repeat(40),
                DocumentState.IN_REVIEW, ReviewStage.MANAGER_APPROVAL, 2,
                "TRACKED_BRANCH", "refs/heads/main", "cfg-1", null, Instant.now(),
                creatorActorRef, initiatedByIdentityId);
    }

    @Test
    void blocksInitiatorCreatorAndContentRevisionEditorsWithSelfApprovalForbidden() {
        UUID actor = UUID.randomUUID();
        UUID other = UUID.randomUUID();

        var asInitiator = versionWith(other.toString(), actor);
        assertThatThrownBy(() -> guard.requireEligible(asInitiator, actor))
                .isInstanceOf(StaffEditException.class)
                .extracting(e -> ((StaffEditException) e).getErrorCode())
                .isEqualTo(ReviewErrorCode.SELF_APPROVAL_FORBIDDEN);

        var asCreatorUppercase = versionWith(" " + actor.toString().toUpperCase(Locale.ROOT) + " ", other);
        assertThatThrownBy(() -> guard.requireEligible(asCreatorUppercase, actor))
                .isInstanceOf(StaffEditException.class)
                .extracting(e -> ((StaffEditException) e).getErrorCode())
                .isEqualTo(ReviewErrorCode.SELF_APPROVAL_FORBIDDEN);

        var asCreatorOnly = versionWith(actor.toString(), null);
        assertThatThrownBy(() -> guard.requireEligible(asCreatorOnly, actor))
                .isInstanceOf(StaffEditException.class)
                .extracting(e -> ((StaffEditException) e).getErrorCode())
                .isEqualTo(ReviewErrorCode.SELF_APPROVAL_FORBIDDEN);

        var editorVersion = versionWith(other.toString(), other);
        when(revisions.existsByTenantIdAndVersionIdAndEditorIdentityId(editorVersion.tenantId(), editorVersion.id(), actor))
                .thenReturn(true);
        assertThatThrownBy(() -> guard.requireEligible(editorVersion, actor))
                .isInstanceOf(StaffEditException.class)
                .extracting(e -> ((StaffEditException) e).getErrorCode())
                .isEqualTo(ReviewErrorCode.SELF_APPROVAL_FORBIDDEN);
    }

    @Test
    void allowsIndependentManagerIncludingLegacyNonUuidCreatorRef() {
        UUID manager = UUID.randomUUID();
        UUID author = UUID.randomUUID();

        var version = versionWith("legacy-system-actor", author);
        when(revisions.existsByTenantIdAndVersionIdAndEditorIdentityId(version.tenantId(), version.id(), manager))
                .thenReturn(false);

        assertThatCode(() -> guard.requireEligible(version, manager)).doesNotThrowAnyException();
        verify(revisions).existsByTenantIdAndVersionIdAndEditorIdentityId(version.tenantId(), version.id(), manager);
    }
}
