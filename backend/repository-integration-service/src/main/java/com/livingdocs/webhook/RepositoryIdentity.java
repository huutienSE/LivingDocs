package com.livingdocs.webhook;

import java.util.Objects;

/** Verified provider repository identity matching C1 $defs.repository. */
public record RepositoryIdentity(String providerRepositoryId, String owner, String name) {
    public RepositoryIdentity {
        if (providerRepositoryId == null || !providerRepositoryId.matches("^[1-9][0-9]*$")) {
            throw new IllegalArgumentException("Invalid provider repository ID");
        }
        if (owner == null || owner.isBlank() || owner.length() > 128) {
            throw new IllegalArgumentException("Invalid repository owner");
        }
        if (name == null || name.isBlank() || name.length() > 128) {
            throw new IllegalArgumentException("Invalid repository name");
        }
    }

    public static RepositoryIdentity fromFullName(String providerRepositoryId, String fullName) {
        Objects.requireNonNull(fullName, "Repository fullName is required");
        String[] parts = fullName.split("/", -1);
        if (parts.length != 2) {
            throw new IllegalArgumentException("Invalid repository full name");
        }
        return new RepositoryIdentity(providerRepositoryId, parts[0], parts[1]);
    }
}
