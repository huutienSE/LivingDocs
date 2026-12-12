package com.livingdocs.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryDisconnectCommand;
import com.livingdocs.model.RepositoryDisconnectOutcome;
import com.livingdocs.model.RepositoryDisconnectResult;
import com.livingdocs.model.S01RepositoryConnectAuthorization;
import com.livingdocs.repository.RepositoryDisconnectionStore;
import com.livingdocs.repository.RepositoryDisconnectionStore.ConnectionScope;
import com.livingdocs.service.impl.RepositoryDisconnectionServiceImpl;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

class RepositoryDisconnectionServiceTests {

    @Test
    void enforcesTenantScopeAuthorizationOrderBeforeAtomicDisconnect() {
        var authority = mock(S01RepositoryConnectAuthority.class);
        var store = mock(RepositoryDisconnectionStore.class);
        var service = new RepositoryDisconnectionServiceImpl(authority, store);

        UUID actorId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        var actor = new GitHubAuthorizationUser(actorId, "jwt-token");
        var command = new RepositoryDisconnectCommand(actor, repoId, "No longer needed", "corr-1");
        var authz = new S01RepositoryConnectAuthorization(actorId, tenantId, workspaceId, 9L, UUID.randomUUID(), Instant.now());
        var expected = new RepositoryDisconnectResult(
                repoId, workspaceId, UUID.randomUUID(), "987654", "acme/payment-api",
                "DISCONNECTED", "v1:13:4", 13L, Instant.now(), "No longer needed", Instant.now(),
                RepositoryDisconnectOutcome.DISCONNECTED);

        when(authority.tenant(actor, "corr-1")).thenReturn(tenantId);
        when(store.findScope(tenantId, repoId)).thenReturn(Optional.of(new ConnectionScope(workspaceId, "ACTIVE")));
        when(authority.authorize(actor, workspaceId, "corr-1")).thenReturn(authz);
        when(store.disconnect(tenantId, workspaceId, repoId, actorId, "No longer needed", "corr-1")).thenReturn(expected);

        RepositoryDisconnectResult actual = service.disconnect(command);

        assertSame(expected, actual);
        InOrder order = inOrder(authority, store);
        order.verify(authority).tenant(actor, "corr-1");
        order.verify(store).findScope(tenantId, repoId);
        order.verify(authority).authorize(actor, workspaceId, "corr-1");
        order.verify(store).disconnect(tenantId, workspaceId, repoId, actorId, "No longer needed", "corr-1");
        order.verifyNoMoreInteractions();
    }

    @Test
    void failsClosedWith404WhenRepositoryNotFoundInTenant() {
        var authority = mock(S01RepositoryConnectAuthority.class);
        var store = mock(RepositoryDisconnectionStore.class);
        var service = new RepositoryDisconnectionServiceImpl(authority, store);

        UUID tenantId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        var actor = new GitHubAuthorizationUser(UUID.randomUUID(), "jwt-token");
        when(authority.tenant(actor, "corr-404")).thenReturn(tenantId);
        when(store.findScope(tenantId, repoId)).thenReturn(Optional.empty());

        var ex = assertThrows(RepositoryConnectionException.class,
                () -> service.disconnect(new RepositoryDisconnectCommand(actor, repoId, null, "corr-404")));
        assertEquals(RepositoryConnectionError.REPOSITORY_NOT_FOUND, ex.getError());
        verify(authority, never()).authorize(any(), any(), any());
        verify(store, never()).disconnect(any(), any(), any(), any(), any(), any());
    }

    @Test
    void failsClosedWhenS01DeniesOrIsUnavailableOrTenantMismatches() {
        var authority = mock(S01RepositoryConnectAuthority.class);
        var store = mock(RepositoryDisconnectionStore.class);
        var service = new RepositoryDisconnectionServiceImpl(authority, store);

        UUID actorId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID otherTenant = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        var actor = new GitHubAuthorizationUser(actorId, "jwt-token");

        when(authority.tenant(actor, "corr-deny")).thenReturn(tenantId);
        when(store.findScope(tenantId, repoId)).thenReturn(Optional.of(new ConnectionScope(workspaceId, "ACTIVE")));
        when(authority.authorize(actor, workspaceId, "corr-deny"))
                .thenThrow(new RepositoryConnectionException(RepositoryConnectionError.FORBIDDEN_SCOPE));

        var forbidden = assertThrows(RepositoryConnectionException.class,
                () -> service.disconnect(new RepositoryDisconnectCommand(actor, repoId, null, "corr-deny")));
        assertEquals(RepositoryConnectionError.FORBIDDEN_SCOPE, forbidden.getError());

        when(authority.tenant(actor, "corr-mismatch")).thenReturn(tenantId);
        when(authority.authorize(actor, workspaceId, "corr-mismatch"))
                .thenReturn(new S01RepositoryConnectAuthorization(actorId, otherTenant, workspaceId, 1L, UUID.randomUUID(), Instant.now()));

        var mismatch = assertThrows(RepositoryConnectionException.class,
                () -> service.disconnect(new RepositoryDisconnectCommand(actor, repoId, null, "corr-mismatch")));
        assertEquals(RepositoryConnectionError.FORBIDDEN_SCOPE, mismatch.getError());

        when(authority.tenant(actor, "corr-unavail-1"))
                .thenThrow(new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE));
        var s01DownOnTenant = assertThrows(RepositoryConnectionException.class,
                () -> service.disconnect(new RepositoryDisconnectCommand(actor, repoId, null, "corr-unavail-1")));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE, s01DownOnTenant.getError());

        when(authority.tenant(actor, "corr-unavail-2")).thenReturn(tenantId);
        when(authority.authorize(actor, workspaceId, "corr-unavail-2"))
                .thenThrow(new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE));
        var s01DownOnAuthorize = assertThrows(RepositoryConnectionException.class,
                () -> service.disconnect(new RepositoryDisconnectCommand(actor, repoId, null, "corr-unavail-2")));
        assertEquals(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE, s01DownOnAuthorize.getError());

        when(authority.tenant(actor, "corr-null-tenant")).thenReturn(null);
        var nullTenant = assertThrows(RepositoryConnectionException.class,
                () -> service.disconnect(new RepositoryDisconnectCommand(actor, repoId, null, "corr-null-tenant")));
        assertEquals(RepositoryConnectionError.FORBIDDEN_SCOPE, nullTenant.getError());

        var unauth = assertThrows(RepositoryConnectionException.class,
                () -> service.disconnect(new RepositoryDisconnectCommand(
                        new GitHubAuthorizationUser(actorId, "  "), repoId, null, "corr-unauth")));
        assertEquals(RepositoryConnectionError.UNAUTHENTICATED, unauth.getError());

        verify(store, never()).disconnect(any(), any(), any(), any(), any(), any());
    }
}
