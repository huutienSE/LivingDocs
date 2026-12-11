package com.livingdocs.service.impl;
import com.livingdocs.service.S01RepositoryConnectAuthority;
import com.livingdocs.model.TrackedBranchConfiguration;

import com.livingdocs.client.*;
import com.livingdocs.model.*;
import com.livingdocs.repository.TrackedBranchStore;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class TrackedBranchServiceImpl implements com.livingdocs.service.TrackedBranchService {
    private final TrackedBranchStore store;
    private final S01RepositoryConnectAuthority authority;
    private final GitHubInstallationTokenProvider tokens;
    private final GitHubSourceClient github;

    private final org.springframework.transaction.support.TransactionTemplate transaction;
    public TrackedBranchServiceImpl(TrackedBranchStore store,S01RepositoryConnectAuthority authority,
            GitHubInstallationTokenProvider tokens,GitHubSourceClient github,org.springframework.transaction.PlatformTransactionManager manager) {
        this.store=store;this.authority=authority;this.tokens=tokens;this.github=github;
        this.transaction=new org.springframework.transaction.support.TransactionTemplate(manager);
        transaction.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        transaction.setTimeout(3);
    }

    public TrackedBranchConfiguration read(GitHubAuthorizationUser actor, UUID id, String correlation) {
        UUID tenant = authority.tenant(actor, correlation);
        var snapshot = store.read(tenant, id);
        // API-039 checks the VERIFIED grant against S02's binding proof, independently of configRevision.
        authority.authorizeRepository(actor, tenant, snapshot.workspaceId(), id, "TRACKED_BRANCH_READ", correlation);
        return view(store.read(tenant, id));
    }

    public TrackedBranchConfiguration configure(GitHubAuthorizationUser actor, UUID id, String expected, List<String> refs, String correlation) {
        if (expected == null || !expected.matches("v1:[1-9][0-9]*:[1-9][0-9]*") || expected.length()>255
                || refs == null || refs.size()>100 || new HashSet<>(refs).size()!=refs.size()
                || refs.stream().anyMatch(ref -> !TargetKind.BRANCH.isValidRef(ref)))
            throw new com.livingdocs.exception.RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        var desired = refs.stream().sorted((a,b)->Arrays.compareUnsigned(a.getBytes(java.nio.charset.StandardCharsets.UTF_8),b.getBytes(java.nio.charset.StandardCharsets.UTF_8))).toList();
        UUID tenant = authority.tenant(actor, correlation);
        var snapshot = store.read(tenant,id);
        authority.authorizeRepository(actor,tenant,snapshot.workspaceId(),id,"TRACKED_BRANCH_CONFIGURE",correlation);
        if (snapshot.trackedBranches().equals(desired)) return view(snapshot);
        if (!expected.equals(snapshot.configRevision()))
            throw new com.livingdocs.exception.RepositoryConnectionException(RepositoryConnectionError.CONFIG_CHANGED);
        {
            try {
                var access = tokens.openRepository(new SourceScope(tenant,snapshot.workspaceId()),snapshot.installationRef(),
                        snapshot.externalRepoId(),snapshot.credentialRef(),snapshot.configRevision());
                for (String ref : desired) {
                    GitHubAuthorizationDeadline.check();
                    if (github.readBranch(access,ref).isEmpty())
                    throw new com.livingdocs.exception.RepositoryConnectionException(RepositoryConnectionError.BRANCH_NOT_FOUND);
                }
            } catch (com.livingdocs.exception.SourceApiException failure) {
                throw new com.livingdocs.exception.RepositoryConnectionException(RepositoryConnectionError.GITHUB_VERIFICATION_UNAVAILABLE);
            }
        }
        GitHubAuthorizationDeadline.check();
        return view(transaction.execute(status->store.replace(tenant,id,expected,desired,actor.getIdentityId(),correlation)));
    }

    static TrackedBranchConfiguration view(TrackedBranchStore.Snapshot s) {
        return new TrackedBranchConfiguration(s.repositoryConnectionId(), s.defaultBranch(), s.trackedBranches(), s.configRevision());
    }

}
