package com.livingdocs.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Internal read-model record for a persisted repository connection row. */
public final class RepositoryConnectionListRecord {
    private final UUID repositoryConnectionId;
    private final UUID githubConnectionId;
    private final String externalRepoId;
    private final String repositoryFullName;
    private final String defaultBranch;
    private final String status;
    private final Instant createdAt;
    private final Instant updatedAt;

    public RepositoryConnectionListRecord(
            UUID repositoryConnectionId,
            UUID githubConnectionId,
            String externalRepoId,
            String repositoryFullName,
            String defaultBranch,
            String status,
            Instant createdAt,
            Instant updatedAt) {
        this.repositoryConnectionId = Objects.requireNonNull(repositoryConnectionId, "repositoryConnectionId");
        this.githubConnectionId = Objects.requireNonNull(githubConnectionId, "githubConnectionId");
        this.externalRepoId = Objects.requireNonNull(externalRepoId, "externalRepoId");
        this.repositoryFullName = repositoryFullName;
        this.defaultBranch = defaultBranch;
        this.status = Objects.requireNonNull(status, "status");
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
        this.updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
    }

    public UUID getRepositoryConnectionId() {
        return repositoryConnectionId;
    }

    public UUID getGithubConnectionId() {
        return githubConnectionId;
    }

    public String getExternalRepoId() {
        return externalRepoId;
    }

    public String getRepositoryFullName() {
        return repositoryFullName;
    }

    public String getDefaultBranch() {
        return defaultBranch;
    }

    public String getStatus() {
        return status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
