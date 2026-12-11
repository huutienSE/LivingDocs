package com.livingdocs.model;

import java.util.Set;

/** Canonical persisted status values for repository.repository_connections (D03, Q2). */
public final class RepositoryConnectionStatus {
    public static final String ACTIVE = "ACTIVE";
    public static final String INACTIVE = "INACTIVE";
    public static final String REAUTHORIZATION_REQUIRED = "REAUTHORIZATION_REQUIRED";
    public static final String DISCONNECTED = "DISCONNECTED";
    public static final String DELETED = "DELETED";

    public static final Set<String> ALL_CANONICAL = Set.of(
            ACTIVE, INACTIVE, REAUTHORIZATION_REQUIRED, DISCONNECTED, DELETED);

    public static final Set<String> CONSUMER_USABLE_STATUSES = Set.of(ACTIVE);

    /** Non-deleted canonical statuses valid in public Admin read responses (API-048, API-049). */
    public static final Set<String> ADMIN_VISIBLE_STATUSES = Set.of(
            ACTIVE, INACTIVE, REAUTHORIZATION_REQUIRED, DISCONNECTED);

    private RepositoryConnectionStatus() {
    }

    public static boolean isConsumerUsable(String status) {
        return status != null && CONSUMER_USABLE_STATUSES.contains(status);
    }

    public static boolean isAdminVisible(String status) {
        return status != null && ADMIN_VISIBLE_STATUSES.contains(status);
    }
}
