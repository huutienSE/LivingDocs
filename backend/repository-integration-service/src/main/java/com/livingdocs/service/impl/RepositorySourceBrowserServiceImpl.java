package com.livingdocs.service.impl;

import com.livingdocs.model.GitHubAuthorizationDeadline;
import com.livingdocs.client.GitHubInstallationTokenProvider;
import com.livingdocs.client.GitHubInstallationTokenProvider.RepositoryAccess;
import com.livingdocs.client.GitHubSourceClient;
import com.livingdocs.client.GitHubSourceClient.DiffFile;
import com.livingdocs.client.S01AccessContextClient;
import com.livingdocs.config.RepositoryConnectionListProperties;
import com.livingdocs.dto.response.CommitDetailView;
import com.livingdocs.dto.response.CommitListView;
import com.livingdocs.dto.response.CommitSummaryView;
import com.livingdocs.dto.response.PullRequestDetailView;
import com.livingdocs.dto.response.PullRequestListView;
import com.livingdocs.dto.response.PullRequestSummaryView;
import com.livingdocs.dto.response.SourceDiffFileView;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.exception.SourceApiException;
import com.livingdocs.model.GitHubAuthorizationError;
import com.livingdocs.model.GitHubAuthorizationUser;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.S01AccessSnapshot;
import com.livingdocs.model.SourceScope;
import com.livingdocs.repository.TrackedBranchStore;
import com.livingdocs.service.RepositorySourceBrowserService;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Authorizes API-053/054/055 via fresh S01 API-038 scope and delegates bounded reads to GitHubSourceClient. */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class RepositorySourceBrowserServiceImpl implements RepositorySourceBrowserService {

    private static final int MAX_PAGE_SIZE = 50;
    private static final Set<String> VALID_PR_STATES = Set.of("open", "closed", "all");

    private final S01AccessContextClient accessContextClient;
    private final RepositoryConnectionListProperties listProperties;
    private final TrackedBranchStore trackedBranchStore;
    private final GitHubInstallationTokenProvider tokens;
    private final GitHubSourceClient github;

    @Override
    public PullRequestListView listPullRequests(
            GitHubAuthorizationUser actor,
            UUID repositoryId,
            String state,
            int page,
            int size,
            String correlationId) {
        if (state == null || !VALID_PR_STATES.contains(state) || page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        var ctx = authorizeAndOpen(actor, repositoryId, correlationId);
        try {
            var pageResult = github.listPullRequests(ctx.access(), state, page, size);
            var items = pageResult.items().stream()
                    .map(pr -> new PullRequestSummaryView(
                            pr.number(), pr.title(), pr.state(), pr.headRef(), pr.headSha(),
                            pr.baseRef(), pr.baseSha(), pr.authorLogin(), pr.updatedAt(), pr.draft()))
                    .toList();
            return new PullRequestListView(repositoryId, state, page, size, pageResult.hasMore(), items);
        } catch (SourceApiException unavailable) {
            throw new RepositoryConnectionException(RepositoryConnectionError.GITHUB_VERIFICATION_UNAVAILABLE);
        }
    }

    @Override
    public PullRequestDetailView getPullRequest(
            GitHubAuthorizationUser actor,
            UUID repositoryId,
            int prNumber,
            boolean includeFiles,
            String correlationId) {
        if (prNumber <= 0) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        var ctx = authorizeAndOpen(actor, repositoryId, correlationId);
        try {
            var pr = github.readPullRequestDetail(ctx.access(), prNumber, includeFiles)
                    .orElseThrow(() -> new RepositoryConnectionException(RepositoryConnectionError.PULL_REQUEST_NOT_FOUND));
            return new PullRequestDetailView(
                    repositoryId,
                    pr.number(),
                    pr.title(),
                    pr.state(),
                    pr.headRef(),
                    pr.headSha(),
                    pr.baseRef(),
                    pr.baseSha(),
                    pr.authorLogin(),
                    pr.updatedAt(),
                    pr.draft(),
                    pr.additions(),
                    pr.deletions(),
                    pr.changedFiles(),
                    pr.filesTruncated(),
                    toFileViews(pr.files()));
        } catch (SourceApiException unavailable) {
            throw new RepositoryConnectionException(RepositoryConnectionError.GITHUB_VERIFICATION_UNAVAILABLE);
        }
    }

    @Override
    public CommitListView listCommits(
            GitHubAuthorizationUser actor,
            UUID repositoryId,
            String ref,
            int page,
            int size,
            String correlationId) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        var ctx = authorizeAndOpen(actor, repositoryId, correlationId);
        String resolvedRef = normalizeCommitRef(ref, ctx.snapshot().defaultBranch());
        try {
            var pageResult = github.listCommits(ctx.access(), resolvedRef, page, size);
            var items = pageResult.items().stream()
                    .map(commit -> new CommitSummaryView(
                            commit.sha(), commit.shortSha(), commit.messageHeadline(),
                            commit.authorName(), commit.authorLogin(), commit.committedAt(), commit.parentShas()))
                    .toList();
            return new CommitListView(repositoryId, resolvedRef, page, size, pageResult.hasMore(), items);
        } catch (SourceApiException unavailable) {
            throw new RepositoryConnectionException(RepositoryConnectionError.GITHUB_VERIFICATION_UNAVAILABLE);
        }
    }

    @Override
    public CommitDetailView getCommit(
            GitHubAuthorizationUser actor,
            UUID repositoryId,
            String commitSha,
            boolean includeFiles,
            String correlationId) {
        if (commitSha == null || !commitSha.matches("(?i)(?!0{40}$)[0-9a-f]{40}")) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        String normalizedSha = commitSha.toLowerCase(Locale.ROOT);
        var ctx = authorizeAndOpen(actor, repositoryId, correlationId);
        try {
            var detail = github.readCommitDetail(ctx.access(), normalizedSha, includeFiles)
                    .orElseThrow(() -> new RepositoryConnectionException(RepositoryConnectionError.COMMIT_NOT_FOUND));
            return new CommitDetailView(
                    repositoryId,
                    detail.sha(),
                    detail.shortSha(),
                    detail.messageHeadline(),
                    detail.authorName(),
                    detail.authorLogin(),
                    detail.committedAt(),
                    detail.parentShas(),
                    detail.additions(),
                    detail.deletions(),
                    detail.totalFiles(),
                    detail.filesTruncated(),
                    toFileViews(detail.files()));
        } catch (SourceApiException unavailable) {
            throw new RepositoryConnectionException(RepositoryConnectionError.GITHUB_VERIFICATION_UNAVAILABLE);
        }
    }

    private AuthorizedRepository authorizeAndOpen(
            GitHubAuthorizationUser actor,
            UUID repositoryId,
            String correlationId) {
        if (actor == null || actor.getBearerToken() == null || actor.getBearerToken().isBlank()) {
            throw new RepositoryConnectionException(RepositoryConnectionError.UNAUTHENTICATED);
        }
        if (repositoryId == null) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        checkDeadline();
        S01AccessSnapshot accessContext;
        try {
            accessContext = accessContextClient.read(
                    actor,
                    correlationId,
                    listProperties.getS01CallTimeout(),
                    listProperties.getS01SnapshotMaxAge());
        } catch (GitHubAuthorizationException ex) {
            if (ex.getError() == GitHubAuthorizationError.UNAUTHENTICATED) {
                throw new RepositoryConnectionException(RepositoryConnectionError.UNAUTHENTICATED);
            }
            if (ex.getError() == GitHubAuthorizationError.FORBIDDEN_SCOPE) {
                throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND);
            }
            throw new RepositoryConnectionException(RepositoryConnectionError.AUTHORIZATION_SERVICE_UNAVAILABLE);
        }
        UUID tenantId = accessContext.getTenantId();
        if (tenantId == null) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND);
        }
        checkDeadline();
        TrackedBranchStore.Snapshot repo = trackedBranchStore.read(tenantId, repositoryId);
        S01AccessSnapshot.WorkspaceGrant grant = accessContext.getWorkspaceGrants().get(repo.workspaceId());
        if (grant == null || !grant.getPermissions().contains(listProperties.getReadPermission())) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND);
        }
        boolean isAdmin = accessContext.getTenantPermissions().contains(listProperties.getAdminTenantPermission());
        String adminWorkspacePermission = listProperties.getAdminWorkspacePermission();
        if (!isAdmin && adminWorkspacePermission != null && !adminWorkspacePermission.isBlank()) {
            isAdmin = grant.getPermissions().contains(adminWorkspacePermission);
        }
        if (!isAdmin && !grant.getRepositoryIds().contains(repositoryId)) {
            throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND);
        }
        checkDeadline();
        try {
            RepositoryAccess ghAccess = tokens.openRepository(
                    new SourceScope(tenantId, repo.workspaceId()),
                    repo.installationRef(),
                    repo.externalRepoId(),
                    repo.credentialRef(),
                    repo.configRevision());
            return new AuthorizedRepository(repo, ghAccess);
        } catch (SourceApiException unavailable) {
            throw new RepositoryConnectionException(RepositoryConnectionError.GITHUB_VERIFICATION_UNAVAILABLE);
        }
    }

    private static String normalizeCommitRef(String rawRef, String defaultBranch) {
        String candidate = (rawRef == null || rawRef.isBlank()) ? defaultBranch : rawRef;
        if (candidate == null || candidate.isBlank() || candidate.length() > 255
                || candidate.indexOf('\0') >= 0 || candidate.contains("..") || candidate.chars().anyMatch(Character::isWhitespace)) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        return candidate.startsWith("refs/heads/") ? candidate : "refs/heads/" + candidate;
    }

    private static void checkDeadline() {
        try {
            GitHubAuthorizationDeadline.check();
        } catch (GitHubAuthorizationException expired) {
            throw new RepositoryConnectionException(RepositoryConnectionError.GITHUB_VERIFICATION_UNAVAILABLE);
        }
    }

    private static List<SourceDiffFileView> toFileViews(List<DiffFile> files) {
        return files.stream()
                .map(file -> new SourceDiffFileView(
                        file.path(),
                        file.previousPath(),
                        file.status(),
                        file.additions(),
                        file.deletions(),
                        file.blobSha(),
                        file.patch(),
                        file.patchTruncated()))
                .toList();
    }

    private record AuthorizedRepository(TrackedBranchStore.Snapshot snapshot, RepositoryAccess access) {}
}
