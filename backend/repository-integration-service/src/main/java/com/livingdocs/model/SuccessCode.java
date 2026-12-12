package com.livingdocs.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum SuccessCode {
    GITHUB_AUTHORIZATION_CONTEXT_READ("GITHUB_AUTHORIZATION_CONTEXT_READ", "GitHub authorization context retrieved"),
    GITHUB_AUTHORIZATION_CONTEXT_CREATED("GITHUB_AUTHORIZATION_CONTEXT_CREATED", "GitHub authorization context created"),
    GITHUB_INSTALLATIONS_LISTED("GITHUB_INSTALLATIONS_LISTED", "GitHub installations listed"),
    GITHUB_REPOSITORIES_LISTED("GITHUB_REPOSITORIES_LISTED", "GitHub repositories listed"),
    SOURCE_RESOLVED("SOURCE_RESOLVED", "Source resolved"),
    SOURCE_CONTENT_READ("SOURCE_CONTENT_READ", "Exact source content read"),
    REPOSITORY_BINDING_VERIFIED("REPOSITORY_BINDING_VERIFIED", "Repository binding verified"),
    REPOSITORY_CONNECTION_CREATED("REPOSITORY_CONNECTION_CREATED", "Repository connection created"),
    REPOSITORY_CONNECTION_REUSED("REPOSITORY_CONNECTION_REUSED", "Repository connection already active"),
    REPOSITORY_CONNECTION_DISCONNECTED("REPOSITORY_CONNECTION_DISCONNECTED", "Repository connection disconnected"),
    REPOSITORY_CONNECTION_ALREADY_DISCONNECTED("REPOSITORY_CONNECTION_ALREADY_DISCONNECTED", "Repository connection is already disconnected"),
    REPOSITORY_CONNECTION_REAUTHORIZED("REPOSITORY_CONNECTION_REAUTHORIZED", "Repository connection reauthorized"),
    REPOSITORY_CONNECTION_READ("REPOSITORY_CONNECTION_READ", "Repository connection retrieved"),
    REPOSITORY_CONNECTIONS_LISTED("REPOSITORY_CONNECTIONS_LISTED", "Repository connections listed"),
    TRACKED_BRANCHES_READ("TRACKED_BRANCHES_READ", "Tracked branches read"),
    TRACKED_BRANCHES_CONFIGURED("TRACKED_BRANCHES_CONFIGURED", "Tracked branches configured"),
    PULL_REQUESTS_LISTED("PULL_REQUESTS_LISTED", "Pull requests listed"),
    PULL_REQUEST_READ("PULL_REQUEST_READ", "Pull request retrieved"),
    COMMITS_LISTED("COMMITS_LISTED", "Commits listed"),
    COMMIT_READ("COMMIT_READ", "Commit retrieved"),
    SOURCE_VALIDATED("SOURCE_VALIDATED", "Source validated");

    private final String wireCode;
    private final String defaultMessage;
}
