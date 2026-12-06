package com.livingdocs.service.impl;

import com.livingdocs.client.GitHubInstallationTokenProvider;
import com.livingdocs.client.GitHubSourceClient;
import com.livingdocs.client.GitHubSourceClient.Comparison;
import com.livingdocs.client.GitHubSourceClient.ExactBlob;
import com.livingdocs.entity.SourceTargetKey;
import com.livingdocs.exception.SourceApiError;
import com.livingdocs.exception.SourceApiException;
import com.livingdocs.model.SourceResolveRequest;
import com.livingdocs.model.SourceScope;
import com.livingdocs.model.TargetKind;
import com.livingdocs.model.ValidationReason;
import com.livingdocs.repository.JpaConnectionLookup;
import com.livingdocs.service.SourceContentService;
import com.livingdocs.service.SourceResolveService;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Exact GitHub reads bracketed by fresh S02 source observations; incomplete comparisons stay non-actionable. */
@Service
public class SourceContentServiceImpl implements SourceContentService {
    private final SourceResolveService resolver;
    private final JpaConnectionLookup connections;
    private final GitHubInstallationTokenProvider tokens;
    private final GitHubSourceClient github;

    public SourceContentServiceImpl(SourceResolveService resolver, JpaConnectionLookup connections,
                                    GitHubInstallationTokenProvider tokens, GitHubSourceClient github) {
        this.resolver = resolver;
        this.connections = connections;
        this.tokens = tokens;
        this.github = github;
    }

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Result read(SourceScope scope, Request request) {
        if (request == null || request.repositoryConnectionId() == null || request.targetKind() == null
                || !request.targetKind().isValidRef(request.targetRef()) || request.mode() == null
                || request.page() < 0 || request.size() < 1 || request.size() > 100
                || !sha(request.headSha()) || (request.baseSha() != null && !sha(request.baseSha()))
                || request.targetKind() == TargetKind.PR && request.baseSha() == null
                || request.mode() == com.livingdocs.dto.request.SourceContentHttpRequest.Mode.FILE
                && request.beforePath() == null && request.afterPath() == null) {
            throw new SourceApiException(SourceApiError.INVALID_REQUEST);
        }
        var first = resolve(scope, request);
        var access = connections.findTarget(scope, request.repositoryConnectionId(), request.targetKind(), request.targetRef())
                .filter(JpaConnectionLookup.TargetContext::isAllowed)
                .orElseThrow(() -> new SourceApiException(SourceApiError.UNKNOWN_REF));
        var connection = access.getConnection();
        var head = access.getObservedHead();
        if (!connection.active() || head == null || !request.headSha().equalsIgnoreCase(head.getHeadSha())
                || !first.configRevision().equals(connection.configRevision())) {
            throw new SourceApiException(SourceApiError.STALE_SHA);
        }
        if (request.targetKind() == TargetKind.PR
                && !request.baseSha().equalsIgnoreCase(head.getBaseSha())) {
            throw new SourceApiException(SourceApiError.STALE_SHA);
        }
        long generation = head.getTargetGeneration();
        var githubAccess = tokens.openRepository(scope, access.getInstallationRef(), access.getExternalRepoId(),
                access.getCredentialRef(), connection.configRevision());
        Comparison comparison = request.baseSha() == null ? null
                : github.compare(githubAccess, request.baseSha(), request.headSha());
        // GitHub's compare file set is based on the merge base. It is not evidence
        // for an exact pinned-base comparison when the branch base has advanced.
        boolean complete = comparison != null && comparison.complete()
                && comparison.mergeBaseSha().equalsIgnoreCase(request.baseSha());
        List<GitHubSourceClient.ChangedFile> files = comparison == null ? List.of() : comparison.files();
        ExactBlob before = null, after = null;
        if (request.mode() == com.livingdocs.dto.request.SourceContentHttpRequest.Mode.FILE) {
            if (request.beforePath() != null && request.baseSha() != null) {
                before = github.readBlob(githubAccess, request.baseSha(), request.beforePath()).orElse(null);
            }
            if (request.afterPath() != null) {
                after = github.readBlob(githubAccess, request.headSha(), request.afterPath()).orElse(null);
            }
            if (complete && (files.stream().noneMatch(file -> matches(file, request))
                    || request.beforePath() != null && before == null
                    || request.afterPath() != null && after == null)) {
                // A path may be read for inspection, but cannot be claimed as changed-file evidence.
                complete = false;
            }
        }
        var last = resolve(scope, request);
        var lastHead = connections.findTarget(scope, request.repositoryConnectionId(), request.targetKind(), request.targetRef())
                .map(JpaConnectionLookup.TargetContext::getObservedHead).orElse(null);
        if (!first.sourceRevision().equals(last.sourceRevision()) || lastHead == null
                || lastHead.getTargetGeneration() != generation
                || request.targetKind() == TargetKind.PR
                    && !request.baseSha().equalsIgnoreCase(lastHead.getBaseSha())) {
            throw new SourceApiException(SourceApiError.STALE_SHA);
        }
        int offset;
        try { offset = Math.multiplyExact(request.page(), request.size()); }
        catch (ArithmeticException failure) { throw new SourceApiException(SourceApiError.INVALID_REQUEST); }
        int start = Math.min(offset, files.size());
        int end = (int) Math.min((long) offset + request.size(), files.size());
        List<GitHubSourceClient.ChangedFile> page = request.mode() == com.livingdocs.dto.request.SourceContentHttpRequest.Mode.MANIFEST
                ? files.subList(start, end) : List.of();
        return new Result(request.repositoryConnectionId(), request.targetKind(), request.targetRef(),
                request.headSha().toLowerCase(Locale.ROOT), head.getSourceRepositoryId(),
                connection.configRevision(), head.getBaseRef(), request.baseSha(),
                comparison == null ? null : comparison.mergeBaseSha(), generation,
                complete ? "COMPLETE" : "PARTIAL", request.page(), request.size(), files.size(), page, before, after);
    }

    private com.livingdocs.model.SourceResolveResult resolve(SourceScope scope, Request request) {
        var result = resolver.resolve(scope, new SourceResolveRequest(request.repositoryConnectionId(),
                request.targetKind(), request.targetRef(), request.headSha()));
        if (result.reason() != ValidationReason.CURRENT) throw new SourceApiException(SourceApiError.from(result.reason()));
        return result;
    }

    private static boolean sha(String value) {
        return value != null && value.matches("(?i)(?!0{40}$)[0-9a-f]{40}");
    }

    private static boolean matches(GitHubSourceClient.ChangedFile file, Request request) {
        return switch (file.status()) {
            case "added" -> request.beforePath() == null
                    && file.path().equals(request.afterPath());
            case "removed" -> request.afterPath() == null
                    && file.path().equals(request.beforePath());
            case "renamed" -> file.previousPath().equals(request.beforePath())
                    && file.path().equals(request.afterPath());
            default -> file.path().equals(request.beforePath())
                    && file.path().equals(request.afterPath());
        };
    }
}
