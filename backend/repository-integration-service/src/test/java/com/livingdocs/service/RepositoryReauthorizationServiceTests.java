package com.livingdocs.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionStatus;
import com.livingdocs.model.RepositoryReauthorizeCommand;
import com.livingdocs.model.RepositoryReauthorizeResult;
import com.livingdocs.model.S01RepositoryConnectAuthorization;
import com.livingdocs.model.VerifiedRepositoryEvidence;
import com.livingdocs.repository.RepositoryReauthorizationStore;
import com.livingdocs.service.impl.RepositoryReauthorizationServiceImpl;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** Unit tests for RepositoryReauthorizationServiceImpl orchestration order and fail-closed guards. */
class RepositoryReauthorizationServiceTests {

    private static final UUID ACTOR = UUID.fromString("15910000-0000-4000-8000-000000000001");
    private static final UUID TENANT = UUID.fromString("15910000-0000-4000-8000-000000000002");
    private static final UUID WORKSPACE = UUID.fromString("15910000-0000-4000-8000-000000000003");
    private static final UUID REPO_ID = UUID.fromString("15910000-0000-4000-8000-000000000004");
    private static final UUID CONTEXT_ID = UUID.fromString("15910000-0000-4000-8000-000000000005");
    private static final UUID GITHUB_ID = UUID.fromString("15910000-0000-4000-8000-000000000006");

    private S01RepositoryConnectAuthority authority;
    private GitHubRepositoryEvidenceVerifier verifier;
    private RepositoryReauthorizationStore store;
    private RepositoryReauthorizationServiceImpl service;

    @BeforeEach
    void setUp() {
        authority = mock(S01RepositoryConnectAuthority.class);
        verifier = mock(GitHubRepositoryEvidenceVerifier.class);
        store = mock(RepositoryReauthorizationStore.class);
        service = new RepositoryReauthorizationServiceImpl(authority, verifier, store);
    }

    @Test
    void enforcesAuthorityOrderThenVerifierThenAtomicStore() {
        var actor = new GitHubAuthorizationUser(ACTOR, "jwt");
        var evidence = new VerifiedRepositoryEvidence(
                CONTEXT_ID, 2L, "app-1", "v1", Instant.now().plusSeconds(300),
                "9001", "github-app://secret/9001", "987654", "acme/payment-api", "main");
        var expected = new RepositoryReauthorizeResult(
                REPO_ID, WORKSPACE, GITHUB_ID, "987654", "acme/payment-api", "main",
                RepositoryConnectionStatus.ACTIVE, "v1:14:5", 14L, Instant.now());

        when(authority.tenant(actor, "corr-1")).thenReturn(TENANT);
        when(store.findTarget(TENANT, REPO_ID))
                .thenReturn(Optional.of(new RepositoryReauthorizationStore.ReauthorizationTarget(
                        WORKSPACE, "987654", RepositoryConnectionStatus.DISCONNECTED)));
        when(authority.authorize(actor, WORKSPACE, "corr-1"))
                .thenReturn(new S01RepositoryConnectAuthorization(
                        ACTOR, TENANT, WORKSPACE, 1L, UUID.randomUUID(), Instant.now()));
        when(verifier.verify(actor, TENANT, WORKSPACE, CONTEXT_ID, "9001", 1, "987654", 1, "corr-1"))
                .thenReturn(evidence);
        when(store.reauthorize(TENANT, WORKSPACE, REPO_ID, ACTOR, evidence, "corr-1"))
                .thenReturn(expected);

        var actual = service.reauthorize(new RepositoryReauthorizeCommand(
                actor, REPO_ID, CONTEXT_ID, "9001", 1, "987654", 1, "corr-1"));

        assertSame(expected, actual);
        InOrder order = inOrder(authority, store, verifier);
        order.verify(authority).tenant(actor, "corr-1");
        order.verify(store).findTarget(TENANT, REPO_ID);
        order.verify(authority).authorize(actor, WORKSPACE, "corr-1");
        order.verify(verifier).verify(actor, TENANT, WORKSPACE, CONTEXT_ID, "9001", 1, "987654", 1, "corr-1");
        order.verify(store).reauthorize(TENANT, WORKSPACE, REPO_ID, ACTOR, evidence, "corr-1");
    }

    @Test
    void blocksRepoSwapBeforeCallingGitHubAndBlocksOnS01DenialOrProviderFailure() {
        var actor = new GitHubAuthorizationUser(ACTOR, "jwt");
        when(authority.tenant(actor, "corr-2")).thenReturn(TENANT);
        when(store.findTarget(TENANT, REPO_ID))
                .thenReturn(Optional.of(new RepositoryReauthorizationStore.ReauthorizationTarget(
                        WORKSPACE, "987654", RepositoryConnectionStatus.DISCONNECTED)));
        when(authority.authorize(actor, WORKSPACE, "corr-2"))
                .thenReturn(new S01RepositoryConnectAuthorization(
                        ACTOR, TENANT, WORKSPACE, 1L, UUID.randomUUID(), Instant.now()));

        RepositoryConnectionException swap = assertThrows(RepositoryConnectionException.class, () ->
                service.reauthorize(new RepositoryReauthorizeCommand(
                        actor, REPO_ID, CONTEXT_ID, "9001", 1, "987655", 1, "corr-2")));
        assertEquals(RepositoryConnectionError.REPOSITORY_IDENTITY_MISMATCH, swap.getError());
        verifyNoInteractions(verifier);
        verify(store, never()).reauthorize(any(), any(), any(), any(), any(), any());

        when(authority.authorize(actor, WORKSPACE, "corr-3"))
                .thenThrow(new RepositoryConnectionException(RepositoryConnectionError.FORBIDDEN_SCOPE));
        when(authority.tenant(actor, "corr-3")).thenReturn(TENANT);
        RepositoryConnectionException denied = assertThrows(RepositoryConnectionException.class, () ->
                service.reauthorize(new RepositoryReauthorizeCommand(
                        actor, REPO_ID, CONTEXT_ID, "9001", 1, "987654", 1, "corr-3")));
        assertEquals(RepositoryConnectionError.FORBIDDEN_SCOPE, denied.getError());
        verifyNoInteractions(verifier);
    }
}
