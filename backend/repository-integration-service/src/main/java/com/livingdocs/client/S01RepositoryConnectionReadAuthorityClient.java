package com.livingdocs.client;

import com.livingdocs.config.RepositoryConnectionListProperties;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.GitHubAuthorizationDeadline;
import com.livingdocs.model.GitHubAuthorizationError;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectionAccessLevel;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionReadAuthorization;
import com.livingdocs.model.S01AccessSnapshot;
import com.livingdocs.service.S01RepositoryConnectionReadAuthority;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Enforces D01/D05/Q1-B1 read authorization for API-048 using S01 API-038 without modifying S01.
 * Maps missing/unauthorized Workspaces to indistinguishable 404 WORKSPACE_NOT_FOUND and fails closed (503) on S01 faults.
 */
@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class S01RepositoryConnectionReadAuthorityClient implements S01RepositoryConnectionReadAuthority {

    private final S01AccessContextClient accessContextClient;
    private final RepositoryConnectionListProperties listProperties;

    /**
     * Resolves fresh S01 read authorization and effective repository scope for API-048:
     * 1) Check request deadline [Reused: GitHubAuthorizationDeadline.check],
     * 2) Fetch fresh S01 API-038 snapshot within s01CallTimeout & s01SnapshotMaxAge [Reused: S01AccessContextClient.read],
     * 3) Enforce Q1-B1 permission-only gate (readPermission + adminTenantPermission) and map denials to 404 WORKSPACE_NOT_FOUND.
     */
    @Override
    public RepositoryConnectionReadAuthorization authorizeRead(
            GitHubAuthorizationUser actor,
            UUID workspaceId,
            String correlationId) {
        if (workspaceId == null) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        S01AccessSnapshot snapshot = readSnapshot(actor, correlationId);
        return authorizeWorkspaceFromSnapshot(snapshot, actor, workspaceId);
    }

    @Override
    public S01AccessSnapshot readSnapshot(GitHubAuthorizationUser actor, String correlationId) {
        if (actor == null || actor.getBearerToken() == null || actor.getBearerToken().isBlank()) {
            throw new RepositoryConnectionException(RepositoryConnectionError.UNAUTHENTICATED);
        }

        // [Reused: GitHubAuthorizationDeadline.check] Abort fast if request budget is already exhausted
        try {
            GitHubAuthorizationDeadline.check();
        } catch (GitHubAuthorizationException expired) {
            throw new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE);
        }

        S01AccessSnapshot snapshot;
        try {
            // [Reused: S01AccessContextClient.read] Validates S01 API-038 envelope, identityId, freshness, and repositoryIds
            snapshot = accessContextClient.read(
                    actor,
                    correlationId,
                    listProperties.getS01CallTimeout(),
                    listProperties.getS01SnapshotMaxAge());
        } catch (GitHubAuthorizationException ex) {
            if (ex.getError() == GitHubAuthorizationError.UNAUTHENTICATED) {
                throw new RepositoryConnectionException(RepositoryConnectionError.UNAUTHENTICATED);
            }
            if (ex.getError() == GitHubAuthorizationError.FORBIDDEN_SCOPE) {
                throw new RepositoryConnectionException(RepositoryConnectionError.WORKSPACE_NOT_FOUND);
            }
            throw new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE);
        }

        if (snapshot.getTenantId() == null) {
            throw new RepositoryConnectionException(RepositoryConnectionError.WORKSPACE_NOT_FOUND);
        }
        return snapshot;
    }

    @Override
    public RepositoryConnectionReadAuthorization authorizeWorkspaceFromSnapshot(
            S01AccessSnapshot snapshot,
            GitHubAuthorizationUser actor,
            UUID workspaceId) {
        if (snapshot == null || snapshot.getTenantId() == null || workspaceId == null) {
            throw new RepositoryConnectionException(RepositoryConnectionError.WORKSPACE_NOT_FOUND);
        }
        S01AccessSnapshot.WorkspaceGrant grant = snapshot.getWorkspaceGrants().get(workspaceId);
        if (grant == null || !grant.getPermissions().contains(listProperties.getReadPermission())) {
            throw new RepositoryConnectionException(RepositoryConnectionError.WORKSPACE_NOT_FOUND);
        }

        boolean isAdmin = snapshot.getTenantPermissions().contains(listProperties.getAdminTenantPermission());
        String adminWorkspacePermission = listProperties.getAdminWorkspacePermission();
        if (!isAdmin && adminWorkspacePermission != null && !adminWorkspacePermission.isBlank()) {
            isAdmin = grant.getPermissions().contains(adminWorkspacePermission);
        }

        RepositoryConnectionAccessLevel accessLevel = isAdmin
                ? RepositoryConnectionAccessLevel.ADMIN
                : RepositoryConnectionAccessLevel.CONSUMER;
        Set<UUID> scopeIds = isAdmin ? Set.of() : grant.getRepositoryIds();

        return new RepositoryConnectionReadAuthorization(
                actor.getIdentityId(),
                snapshot.getTenantId(),
                workspaceId,
                accessLevel,
                scopeIds,
                snapshot.getAuthzRevision(),
                snapshot.getEvaluatedAt());
    }
}
