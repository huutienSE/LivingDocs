package com.livingdocs.service;

import com.livingdocs.client.*;
import com.livingdocs.model.*;
import com.livingdocs.repository.TrackedBranchStore;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service @RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class TrackedBranchService {
    private final TrackedBranchStore store;
    private final S01RepositoryConnectAuthorityClient authority;
    private final GitHubInstallationTokenProvider tokens;
    private final GitHubSourceClient github;

    public View read(GitHubAuthorizationUser actor, UUID id, String correlation) {
        UUID tenant = authority.tenant(actor, correlation);
        var snapshot = store.read(tenant, id);
        // API-039 checks the VERIFIED grant against S02's binding proof, independently of configRevision.
        authority.authorizeRepository(actor, tenant, snapshot.workspaceId(), id, "TRACKED_BRANCH_READ", correlation);
        return view(store.read(tenant, id));
    }

    public View configure(GitHubAuthorizationUser actor, UUID id, String expected, List<String> refs, String correlation) {
        if (expected == null || !expected.matches("v1:[1-9][0-9]*:[1-9][0-9]*") || expected.length()>255
                || refs == null || refs.size()>100 || new HashSet<>(refs).size()!=refs.size()
                || refs.stream().anyMatch(ref -> !TargetKind.BRANCH.isValidRef(ref)))
            throw new com.livingdocs.exception.RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        var desired = refs.stream().sorted().toList();
        UUID tenant = authority.tenant(actor, correlation);
        var snapshot = store.read(tenant,id);
        authority.authorizeRepository(actor,tenant,snapshot.workspaceId(),id,"TRACKED_BRANCH_CONFIGURE",correlation);
        if (snapshot.trackedBranches().equals(desired)) return view(snapshot);
        if (!expected.equals(snapshot.configRevision()))
            throw new com.livingdocs.exception.RepositoryConnectionException(RepositoryConnectionError.CONFIG_CHANGED);
        if (!desired.isEmpty()) {
            try {
                var access = tokens.openRepository(new SourceScope(tenant,snapshot.workspaceId()),snapshot.installationRef(),
                        snapshot.externalRepoId(),snapshot.credentialRef(),snapshot.configRevision());
                for (String ref : desired) if (github.readBranch(access,ref).isEmpty())
                    throw new com.livingdocs.exception.RepositoryConnectionException(RepositoryConnectionError.BRANCH_NOT_FOUND);
            } catch (com.livingdocs.exception.SourceApiException failure) {
                throw new com.livingdocs.exception.RepositoryConnectionException(RepositoryConnectionError.GITHUB_VERIFICATION_UNAVAILABLE);
            }
        }
        return view(store.replace(tenant,id,expected,desired,actor.getIdentityId(),correlation));
    }

    static View view(TrackedBranchStore.Snapshot s) {
        return new View(s.repositoryConnectionId(), s.defaultBranch(), s.trackedBranches(), s.configRevision());
    }
    public record View(UUID repositoryConnectionId, String defaultBranch, List<String> trackedBranches, String configRevision) {}
}
