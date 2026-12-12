package com.livingdocs.service;

import com.livingdocs.dto.response.CommitDetailView;
import com.livingdocs.dto.response.CommitListView;
import com.livingdocs.dto.response.PullRequestDetailView;
import com.livingdocs.dto.response.PullRequestListView;
import com.livingdocs.model.GitHubAuthorizationUser;
import java.util.UUID;

/** Read service for API-053, API-054, and API-055 repository source browsing and diff inspection. */
public interface RepositorySourceBrowserService {
    PullRequestListView listPullRequests(
            GitHubAuthorizationUser actor,
            UUID repositoryId,
            String state,
            int page,
            int size,
            String correlationId);

    PullRequestDetailView getPullRequest(
            GitHubAuthorizationUser actor,
            UUID repositoryId,
            int prNumber,
            boolean includeFiles,
            String correlationId);

    CommitListView listCommits(
            GitHubAuthorizationUser actor,
            UUID repositoryId,
            String ref,
            int page,
            int size,
            String correlationId);

    CommitDetailView getCommit(
            GitHubAuthorizationUser actor,
            UUID repositoryId,
            String commitSha,
            boolean includeFiles,
            String correlationId);
}
