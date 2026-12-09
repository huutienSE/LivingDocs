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

    static View view(TrackedBranchStore.Snapshot s) {
        return new View(s.repositoryConnectionId(), s.defaultBranch(), s.trackedBranches(), s.configRevision());
    }
    public record View(UUID repositoryConnectionId, String defaultBranch, List<String> trackedBranches, String configRevision) {}
}
