package com.livingdocs.service;

import com.livingdocs.client.*;
import com.livingdocs.model.*;
import com.livingdocs.repository.TrackedBranchStore;
import com.livingdocs.exception.RepositoryConnectionException;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TrackedBranchServiceTests {
    final UUID tenant = UUID.randomUUID(), workspace = UUID.randomUUID(), repo = UUID.randomUUID();
    final GitHubAuthorizationUser actor = new GitHubAuthorizationUser(UUID.randomUUID(), "user-token");
    final TrackedBranchStore store = mock(TrackedBranchStore.class);
    final S01RepositoryConnectAuthorityClient authority = mock(S01RepositoryConnectAuthorityClient.class);
    final GitHubInstallationTokenProvider tokens = mock(GitHubInstallationTokenProvider.class);
    final GitHubSourceClient github = mock(GitHubSourceClient.class);
    final TrackedBranchService service = new com.livingdocs.service.impl.TrackedBranchServiceImpl(store, authority, tokens, github, mock(org.springframework.transaction.PlatformTransactionManager.class));
    TrackedBranchStore.Snapshot snapshot(List<String> refs) {
        return new TrackedBranchStore.Snapshot(tenant, workspace, repo, "main", refs, "v1:1:2", "42", "51", "secret-ref", 9);
    }
    void seed(List<String> refs) {
        when(authority.tenant(actor, "corr")).thenReturn(tenant);
        when(store.read(tenant, repo)).thenReturn(snapshot(refs));
    }
    @Test void readUsesFreshReadAuthorityAndNeverDiscoversGithub() {
        seed(List.of("refs/heads/main"));
        var result = service.read(actor, repo, "corr");
        assertEquals(List.of("refs/heads/main"), result.trackedBranches());
        assertEquals("main", result.defaultBranch());
        verify(authority).authorizeRepository(actor, tenant, workspace, repo, "TRACKED_BRANCH_READ", "corr");
        verifyNoInteractions(tokens, github);
    }
    @Test void staleSameSetSucceedsWithoutMutationOrGithub() {
        seed(List.of("refs/heads/main"));
        assertEquals("v1:1:2", service.configure(actor, repo, "v1:9:9", List.of("refs/heads/main"), "corr").configRevision());
        verify(store, never()).replace(any(), any(), any(), any(), any(), any());
        verifyNoInteractions(tokens, github);
        verify(authority).authorizeRepository(actor, tenant, workspace, repo, "TRACKED_BRANCH_CONFIGURE", "corr");
    }
    @Test void emptySetIsARealReplacementWithoutImplicitDefaultBranch() {
        seed(List.of("refs/heads/main"));
        when(store.replace(eq(tenant), eq(repo), eq("v1:1:2"), eq(List.of()), eq(actor.getIdentityId()), eq("corr")))
                .thenReturn(snapshot(List.of()));
        assertTrue(service.configure(actor, repo, "v1:1:2", List.of(), "corr").trackedBranches().isEmpty());
        verify(tokens).openRepository(any(),eq("51"),eq("42"),eq("secret-ref"),eq("v1:1:2"));
        verifyNoInteractions(github);
    }
    @Test void changedStaleSetAndInvalidRefsAreRejected() {
        seed(List.of());
        assertThrows(RepositoryConnectionException.class, () -> service.configure(actor, repo, "v1:9:9", List.of("refs/heads/main"), "corr"));
        for (List<String> refs : List.of(List.of("main"), List.of("refs/heads/a..b"), List.of("refs/heads/main", "refs/heads/main")))
            assertThrows(RepositoryConnectionException.class, () -> service.configure(actor, repo, "v1:1:2", refs, "corr"));
        verifyNoInteractions(github);
    }
    @Test void expiredRequestAfterProviderVerificationCannotMutateConfiguration() {
        seed(List.of("refs/heads/main"));
        try(var deadline=GitHubAuthorizationDeadline.bind(System.nanoTime()-1)) {
            assertThrows(com.livingdocs.exception.GitHubAuthorizationException.class,
                    ()->service.configure(actor,repo,"v1:1:2",List.of(),"corr"));
        }
        verify(store,never()).replace(any(),any(),any(),any(),any(),any());
    }
    @Test void deniedAuthorityCannotReadOrMutateConfiguration() {
        seed(List.of());
        doThrow(new RepositoryConnectionException(RepositoryConnectionError.FORBIDDEN_SCOPE)).when(authority)
                .authorizeRepository(actor, tenant, workspace, repo, "TRACKED_BRANCH_READ", "corr");
        assertThrows(RepositoryConnectionException.class, () -> service.read(actor, repo, "corr"));
    }
}
