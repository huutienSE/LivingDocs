package com.livingdocs.document.security;

import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.exception.*;
import java.util.Set;
import java.util.UUID;

/** Internal trusted context; never deserialized from a request body or user headers. */
public record ActorContext(UUID identityId, UUID tenantId, Set<WorkspaceGrant> grants) {
    public ActorContext { grants = Set.copyOf(grants); }

    public record WorkspaceGrant(UUID workspaceId, Set<String> roles, Set<UUID> repositoryIds) {
        public WorkspaceGrant {
            roles = Set.copyOf(roles);
            repositoryIds = Set.copyOf(repositoryIds);
        }
    }

    /** Manager write scope; grants were already filtered to MANAGER + DOCUMENT_FINAL_APPROVE by the resolver. */
    public void requireManagerScope(DocumentVersion version) {
        if (!tenantId.equals(version.tenantId()) || grants.stream().noneMatch(g ->
                g.workspaceId().equals(version.workspaceId()) && g.roles().contains("MANAGER")
                        && (version.repositoryConnectionId() == null
                            || g.repositoryIds().contains(version.repositoryConnectionId())))) {
            throw new com.livingdocs.document.exception.InsufficientApprovalScopeException();
        }
    }

    /** Read scope for any role that can see the document (API-125). */
    public boolean covers(DocumentVersion version) {
        return tenantId.equals(version.tenantId()) && grants.stream().anyMatch(g ->
                g.workspaceId().equals(version.workspaceId())
                        && (version.repositoryConnectionId() == null
                            || g.repositoryIds().contains(version.repositoryConnectionId())));
    }

    public void requireStaffReview(DocumentVersion version) {
        if (!tenantId.equals(version.tenantId()) || grants.stream().noneMatch(g ->
                g.workspaceId().equals(version.workspaceId()) && g.roles().contains("STAFF")
                        && (version.repositoryConnectionId() == null
                            || g.repositoryIds().contains(version.repositoryConnectionId())))) {
            throw new InsufficientReviewScopeException();
        }
    }
}
