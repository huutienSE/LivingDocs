package com.livingdocs.document.security;

import com.livingdocs.document.model.S01AccessContext;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** DOCUMENT_SCOPE inherits existing workspace/repository grants; no additional document ACL. */
public final class DocumentReadPolicy {
    private DocumentReadPolicy() {}
    public static List<S01AccessContext.Grant> grants(S01AccessContext actor) {
        return actor.grants().stream().filter(g -> g.permissions().containsAll(
                List.of("DOCUMENT_READ", "WORKSPACE_VIEW"))).toList();
    }
    public static boolean permits(List<S01AccessContext.Grant> grants, UUID workspace, UUID repository) {
        return grants.stream().anyMatch(g -> g.workspaceId().equals(workspace)
                && (repository == null || g.repositoryIds().contains(repository)));
    }
    public static Optional<Set<UUID>> permittedRepositories(S01AccessContext actor, UUID workspaceId) {
        var workspaceGrants = grants(actor).stream()
                .filter(g -> g.workspaceId().equals(workspaceId))
                .toList();
        if (workspaceGrants.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(workspaceGrants.stream()
                .flatMap(g -> g.repositoryIds().stream())
                .collect(java.util.stream.Collectors.toUnmodifiableSet()));
    }
}
