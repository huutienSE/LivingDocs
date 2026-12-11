package com.livingdocs.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.Getter;

/** Provider-verified repository access evidence; never holds raw GitHub tokens or keys (D03). */
@Getter
public final class VerifiedRepositoryEvidence {
    private final UUID authorizationContextId;
    private final long contextRowRevision;
    private final String appId;
    private final String appConfigVersion;
    private final Instant contextExpiresAt;
    private final String installationId;
    private final String credentialRef;
    private final String externalRepoId;
    private final String repositoryFullName;
    private final String defaultBranch;

    public VerifiedRepositoryEvidence(UUID authorizationContextId, long contextRowRevision, String appId,
                                      String appConfigVersion, Instant contextExpiresAt, String installationId,
                                      String credentialRef, String externalRepoId, String repositoryFullName,
                                      String defaultBranch) {
        this.authorizationContextId = Objects.requireNonNull(authorizationContextId, "authorizationContextId");
        this.contextRowRevision = contextRowRevision;
        this.appId = Objects.requireNonNull(appId, "appId");
        this.appConfigVersion = Objects.requireNonNull(appConfigVersion, "appConfigVersion");
        this.contextExpiresAt = Objects.requireNonNull(contextExpiresAt, "contextExpiresAt");
        this.installationId = Objects.requireNonNull(installationId, "installationId");
        this.credentialRef = Objects.requireNonNull(credentialRef, "credentialRef");
        this.externalRepoId = Objects.requireNonNull(externalRepoId, "externalRepoId");
        this.repositoryFullName = Objects.requireNonNull(repositoryFullName, "repositoryFullName");
        this.defaultBranch = defaultBranch;
    }
}
