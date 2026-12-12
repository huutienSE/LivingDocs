package com.livingdocs.document;

import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.security.DocumentReadPolicy;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

class DocumentReadPolicyTest {
    @Test
    void readAuthorityIsRoleIndependentAndBoundToOneGrant() {
        var workspace = UUID.randomUUID();
        var repo = UUID.randomUUID();
        var grant = new S01AccessContext.Grant(workspace, Set.of("DEVELOPER"),
                Set.of("DOCUMENT_READ", "WORKSPACE_VIEW"), Set.of(repo));
        var actor = new S01AccessContext(UUID.randomUUID(), UUID.randomUUID(),
                1, Instant.now(), List.of(grant));
        var grants = DocumentReadPolicy.grants(actor);

        assertThat(DocumentReadPolicy.permits(grants, workspace, repo)).isTrue();
        assertThat(DocumentReadPolicy.permits(grants, workspace, null)).isTrue();
        assertThat(DocumentReadPolicy.permits(grants, UUID.randomUUID(), repo)).isFalse();
        assertThat(DocumentReadPolicy.permits(grants, workspace, UUID.randomUUID())).isFalse();
    }

    @Test
    void missingRequiredPermissionDeniesRead() {
        var workspace = UUID.randomUUID();
        var grant = new S01AccessContext.Grant(workspace, Set.of("DEVELOPER"),
                Set.of("DOCUMENT_READ"), Set.of());
        var actor = new S01AccessContext(UUID.randomUUID(), UUID.randomUUID(),
                1, Instant.now(), List.of(grant));

        assertThat(DocumentReadPolicy.grants(actor)).isEmpty();
    }

    @Test
    void permissionsFromDifferentGrantsAreNotCombined() {
        var workspace = UUID.randomUUID();
        var first = new S01AccessContext.Grant(workspace, Set.of("DEVELOPER"),
                Set.of("DOCUMENT_READ"), Set.of());
        var second = new S01AccessContext.Grant(workspace, Set.of("DEVELOPER"),
                Set.of("WORKSPACE_VIEW"), Set.of());
        var actor = new S01AccessContext(UUID.randomUUID(), UUID.randomUUID(),
                1, Instant.now(), List.of(first, second));

        assertThat(DocumentReadPolicy.grants(actor)).isEmpty();
    }
    @Test void permittedRepositoriesUnionsMatchingWorkspaceGrantsAndRejectsMissingPermissions() {
        var workspace = UUID.randomUUID();
        var otherWorkspace = UUID.randomUUID();
        var repoA = UUID.randomUUID();
        var repoB = UUID.randomUUID();
        var repoOther = UUID.randomUUID();
        var actor = new S01AccessContext(UUID.randomUUID(), UUID.randomUUID(), 1, java.time.Instant.now(), List.of(
                new S01AccessContext.Grant(workspace, Set.of("DEVELOPER"), Set.of("DOCUMENT_READ", "WORKSPACE_VIEW"), Set.of(repoA)),
                new S01AccessContext.Grant(workspace, Set.of("STAFF"), Set.of("DOCUMENT_READ", "WORKSPACE_VIEW"), Set.of(repoB)),
                new S01AccessContext.Grant(workspace, Set.of("MANAGER"), Set.of("WORKSPACE_VIEW"), Set.of(repoOther)),
                new S01AccessContext.Grant(otherWorkspace, Set.of("DEVELOPER"), Set.of("DOCUMENT_READ", "WORKSPACE_VIEW"), Set.of(repoOther))));

        assertThat(DocumentReadPolicy.permittedRepositories(actor, workspace)).contains(Set.of(repoA, repoB));
        assertThat(DocumentReadPolicy.permittedRepositories(actor, UUID.randomUUID())).isEmpty();

        var emptyRepoActor = new S01AccessContext(UUID.randomUUID(), UUID.randomUUID(), 1, java.time.Instant.now(), List.of(
                new S01AccessContext.Grant(workspace, Set.of("DEVELOPER"), Set.of("DOCUMENT_READ", "WORKSPACE_VIEW"), Set.of())));
        assertThat(DocumentReadPolicy.permittedRepositories(emptyRepoActor, workspace)).contains(Set.of());

        var missingReadActor = new S01AccessContext(UUID.randomUUID(), UUID.randomUUID(), 1, java.time.Instant.now(), List.of(
                new S01AccessContext.Grant(workspace, Set.of("DEVELOPER"), Set.of("WORKSPACE_VIEW"), Set.of(repoA))));
        assertThat(DocumentReadPolicy.permittedRepositories(missingReadActor, workspace)).isEmpty();
    }
}


