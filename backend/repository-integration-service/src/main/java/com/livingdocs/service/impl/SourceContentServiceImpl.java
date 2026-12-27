package com.livingdocs.service.impl;

import com.livingdocs.client.GitHubInstallationTokenProvider;
import com.livingdocs.client.GitHubSourceClient;
import com.livingdocs.client.GitHubSourceClient.BlobMetadata;
import com.livingdocs.client.GitHubSourceClient.ChangedFile;
import com.livingdocs.client.GitHubSourceClient.ExactBlob;
import com.livingdocs.dto.request.SourceContentHttpRequest.Mode;
import com.livingdocs.entity.SourceTargetHeadEntity;
import com.livingdocs.exception.SourceApiError;
import com.livingdocs.exception.SourceApiException;
import com.livingdocs.model.SourceResolveRequest;
import com.livingdocs.model.SourceScope;
import com.livingdocs.model.TargetKind;
import com.livingdocs.model.ValidationReason;
import com.livingdocs.repository.JpaConnectionLookup;
import com.livingdocs.service.SourceContentService;
import com.livingdocs.service.SourceResolveService;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Exact source reads fenced by the pinned occurrence and fresh authoritative observations. */
@Service
@RequiredArgsConstructor
public class SourceContentServiceImpl implements SourceContentService {
    private final SourceResolveService resolver;
    private final JpaConnectionLookup connections;
    private final GitHubInstallationTokenProvider tokens;
    private final GitHubSourceClient github;
    private final SourceRequestExecutor requests;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Result read(SourceScope scope, Request request) {
        validate(request);
        return requests.execute(() -> readWithinBudget(scope, request));
    }

    private Result readWithinBudget(SourceScope scope, Request request) {
        if (request.mode() == Mode.INSPECT_PATHS) {
            return inspectPathsWithinBudget(scope, request);
        }
        var first = resolve(scope, request);
        var access = connections.findTarget(scope, request.repositoryConnectionId(), request.targetKind(), request.targetRef())
                .filter(JpaConnectionLookup.TargetContext::isAllowed)
                .orElseThrow(() -> new SourceApiException(SourceApiError.UNKNOWN_REF));
        var connection = access.getConnection();
        var head = access.getObservedHead();
        requirePinned(request, head, connection.configRevision());
        var githubAccess = tokens.openRepository(scope, access.getInstallationRef(), access.getExternalRepoId(),
                access.getCredentialRef(), connection.configRevision());
        String comparisonBase = request.targetKind() == TargetKind.PR ? head.getMergeBaseSha() : request.baseSha();
        var comparison = github.compare(githubAccess, comparisonBase, request.headSha());
        boolean complete = comparison.complete();
        List<ChangedFile> files = comparison.files().stream().sorted(Comparator.comparing(ChangedFile::path)).toList();
        if (request.mode() == Mode.DEPENDENCY_FILE) {
            if (!complete || files.stream().noneMatch(file -> request.dependencyAnchorPath().equals(file.path()))) {
                throw invalid();
            }
            String path = request.paths().getFirst();
            ExactBlob before = readDependency(githubAccess, comparisonBase, path);
            ExactBlob after = readDependency(githubAccess, request.headSha(), path);
            verifyStillPinned(scope, request, first);
            boolean readable = dependencyReadable(before) && dependencyReadable(after);
            return new Result(request.repositoryConnectionId(), request.targetKind(), request.targetRef(),
                    request.headSha().toLowerCase(Locale.ROOT), head.getSourceRepositoryId(), connection.configRevision(),
                    head.getBaseRef(), request.baseSha(), comparisonBase, head.getSourceRevision(),
                    readable ? "COMPLETE" : "PARTIAL", 0, 1, files.size(), false,
                    head.getSnapshotFingerprint(), List.of(), before, after);
        }
        int offset;
        try { offset = Math.multiplyExact(request.page(), request.size()); }
        catch (ArithmeticException failure) { throw invalid(); }
        int start = Math.min(offset, files.size());
        int end = (int) Math.min((long) offset + request.size(), files.size());
        List<ChangedFile> selected;
        if (request.mode() == Mode.MANIFEST) {
            selected = files.subList(start, end);
        } else {
            selected = files.stream().filter(file -> matches(file, request)).toList();
            if (selected.size() != 1) throw invalid();
        }
        List<ManifestFile> manifest = new ArrayList<>();
        ExactBlob before = null, after = null;
        for (ChangedFile file : selected) {
            String beforePath = "renamed".equals(file.status()) ? file.previousPath() : file.path();
            BlobMetadata base = "added".equals(file.status()) ? null : github.inspectBlob(githubAccess, comparisonBase, beforePath);
            BlobMetadata next = "removed".equals(file.status()) ? null : github.inspectBlob(githubAccess, request.headSha(), file.path());
            complete &= ("added".equals(file.status()) || base != null && available(base))
                    && ("removed".equals(file.status()) || next != null && available(next));
            manifest.add(new ManifestFile(file.path(), file.previousPath(), file.status(), base, next));
            if (request.mode() == Mode.FILE) {
                if (request.beforePath() != null) {
                    requireBlob(request.beforeBlobSha(), base);
                    before = readBlob(githubAccess, base, beforePath);
                    complete &= "AVAILABLE".equals(before.getAvailability());
                }
                if (request.afterPath() != null) {
                    requireBlob(request.afterBlobSha(), next);
                    after = readBlob(githubAccess, next, file.path());
                    complete &= "AVAILABLE".equals(after.getAvailability());
                }
            }
        }
        verifyStillPinned(scope, request, first);
        return new Result(request.repositoryConnectionId(), request.targetKind(), request.targetRef(),
                request.headSha().toLowerCase(Locale.ROOT), head.getSourceRepositoryId(), connection.configRevision(),
                head.getBaseRef(), request.baseSha(), head.getMergeBaseSha(), head.getSourceRevision(),
                complete ? "COMPLETE" : "PARTIAL", request.page(), request.size(), files.size(),
                request.mode() == Mode.MANIFEST && end < files.size(), head.getSnapshotFingerprint(),
                request.mode() == Mode.MANIFEST ? List.copyOf(manifest) : List.of(), before, after);
    }

    private void verifyStillPinned(SourceScope scope, Request request, com.livingdocs.model.SourceResolveResult first) {
        var last = resolve(scope, request);
        if (!first.sourceRevision().equals(last.sourceRevision())
                || !request.configRevision().equals(last.configRevision())
                || !request.snapshotFingerprint().equals(last.snapshotFingerprint())) {
            throw new SourceApiException(SourceApiError.STALE_SHA);
        }
        // Re-read the durable fence after the authoritative read to detect a concurrently accepted occurrence.
        var current = connections.findTarget(scope, request.repositoryConnectionId(), request.targetKind(), request.targetRef())
                .filter(context -> context.isAllowed() && context.getConnection().active())
                .orElseThrow(() -> new SourceApiException(SourceApiError.STALE_SHA));
        requirePinned(request, current.getObservedHead(), current.getConnection().configRevision());
    }

    private ExactBlob readDependency(GitHubInstallationTokenProvider.RepositoryAccess access, String sha, String path) {
        BlobMetadata metadata = github.inspectBlob(access, sha, path);
        if (metadata == null || "MISSING".equals(metadata.getAvailability())) {
            return new ExactBlob(path, null, null, 0, "MISSING");
        }
        if (metadata.getByteSize() == null || metadata.getByteSize() > 128 * 1024) {
            return new ExactBlob(path, metadata.getBlobSha(), null,
                    metadata.getByteSize() == null ? 0 : metadata.getByteSize(), "TOO_LARGE");
        }
        return readBlob(access, metadata, path);
    }

    private static boolean dependencyReadable(ExactBlob blob) {
        return "AVAILABLE".equals(blob.getAvailability()) || "MISSING".equals(blob.getAvailability());
    }

    private com.livingdocs.model.SourceResolveResult resolve(SourceScope scope, Request request) {
        var result = resolver.resolve(scope, new SourceResolveRequest(request.repositoryConnectionId(),
                request.targetKind(), request.targetRef(), request.headSha()));
        if (result.reason() != ValidationReason.CURRENT) throw new SourceApiException(SourceApiError.from(result.reason()));
        return result;
    }

    private static void requirePinned(Request request, SourceTargetHeadEntity head, String configRevision) {
        if (head == null || head.getHeadState() != SourceTargetHeadEntity.HeadState.PRESENT
                || head.getSourceRevision() != request.targetGeneration()
                || !request.snapshotFingerprint().equals(head.getSnapshotFingerprint())
                || !request.configRevision().equals(configRevision)
                || !request.headSha().equalsIgnoreCase(head.getHeadSha())
                || request.targetKind() == TargetKind.PR && !request.baseSha().equalsIgnoreCase(head.getBaseSha())) {
            throw new SourceApiException(SourceApiError.STALE_SHA);
        }
    }

    private Result inspectPathsWithinBudget(SourceScope scope, Request request) {
        var access = connections.findTarget(scope, request.repositoryConnectionId(), request.targetKind(), request.targetRef())
                .filter(JpaConnectionLookup.TargetContext::isAllowed)
                .orElseThrow(() -> new SourceApiException(SourceApiError.UNKNOWN_REF));
        var connection = access.getConnection();
        if (!connection.active()) {
            throw new SourceApiException(SourceApiError.UNKNOWN_REF);
        }
        var head = access.getObservedHead();
        var githubAccess = tokens.openRepository(scope, access.getInstallationRef(), access.getExternalRepoId(),
                access.getCredentialRef(), connection.configRevision());
        String normalizedHead = request.headSha().toLowerCase(Locale.ROOT);
        List<InspectedPath> inspected = new ArrayList<>();
        boolean complete = true;
        for (String path : request.paths()) {
            BlobMetadata meta = github.inspectBlob(githubAccess, normalizedHead, path);
            boolean isAvailable = meta != null && "AVAILABLE".equals(meta.getAvailability());
            complete &= isAvailable;
            inspected.add(new InspectedPath(
                    path,
                    meta != null ? meta.getAvailability() : "MISSING",
                    meta != null ? meta.getBlobSha() : null,
                    meta != null ? meta.getByteSize() : null));
        }
        String sourceRepoId = head != null && head.getSourceRepositoryId() != null
                ? head.getSourceRepositoryId()
                : access.getExternalRepoId();
        long generation = head != null && head.getSourceRevision() >= 1 ? head.getSourceRevision() : 1L;
        String fingerprint = head != null && head.getSnapshotFingerprint() != null
                ? head.getSnapshotFingerprint()
                : "0".repeat(64);
        return new Result(
                request.repositoryConnectionId(),
                request.targetKind(),
                request.targetRef(),
                normalizedHead,
                sourceRepoId,
                connection.configRevision(),
                head != null ? head.getBaseRef() : null,
                head != null ? head.getBaseSha() : null,
                head != null ? head.getMergeBaseSha() : null,
                generation,
                complete ? "COMPLETE" : "PARTIAL",
                0,
                inspected.size(),
                inspected.size(),
                false,
                fingerprint,
                List.of(),
                null,
                null,
                List.copyOf(inspected));
    }

    private static void validate(Request request) {
        if (request == null || request.repositoryConnectionId() == null || request.targetKind() == null
                || !request.targetKind().isValidRef(request.targetRef()) || request.mode() == null
                || !sha(request.headSha())) {
            throw invalid();
        }
        if (request.mode() == Mode.INSPECT_PATHS) {
            if (request.paths() == null || request.paths().isEmpty() || request.paths().size() > 50
                    || request.beforePath() != null || request.afterPath() != null
                    || request.beforeBlobSha() != null || request.afterBlobSha() != null) {
                throw invalid();
            }
            var unique = new java.util.HashSet<String>();
            for (String path : request.paths()) {
                if (!validPath(path) || !unique.add(path)) {
                    throw invalid();
                }
            }
            return;
        }
        if (request.mode() == Mode.DEPENDENCY_FILE) {
            if (request.page() != 0 || request.size() != 1 || !dependencyPath(request.dependencyAnchorPath())
                    || request.paths() == null || request.paths().size() != 1 || !dependencyPath(request.paths().getFirst())
                    || request.beforePath() != null || request.afterPath() != null
                    || request.beforeBlobSha() != null || request.afterBlobSha() != null) throw invalid();
        } else if (request.dependencyAnchorPath() != null || request.paths() != null && !request.paths().isEmpty()) {
            throw invalid();
        }
        if (request.page() < 0 || request.size() < 1 || request.size() > 100
                || !sha(request.baseSha())
                || request.targetGeneration() == null || request.targetGeneration() < 1
                || request.configRevision() == null || request.configRevision().isBlank()
                || request.snapshotFingerprint() == null || !request.snapshotFingerprint().matches("[0-9a-f]{64}")
                || request.mode() == Mode.FILE && (request.beforePath() == null && request.afterPath() == null
                    || request.beforePath() != null && !sha(request.beforeBlobSha())
                    || request.afterPath() != null && !sha(request.afterBlobSha()))) throw invalid();
    }

    private static boolean dependencyPath(String path) {
        return validPath(path) && path.matches("(?:[a-zA-Z0-9_@.-]+/)*[a-zA-Z0-9_@.-]+\\.jsx?")
                && java.util.Arrays.stream(path.split("/")).noneMatch(segment -> segment.startsWith("."));
    }

    private static boolean validPath(String path) {
        if (path == null || path.isBlank() || path.length() > 1024 || path.startsWith("/")
                || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) {
            return false;
        }
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                return false;
            }
        }
        return true;
    }

    private static boolean available(BlobMetadata blob) { return blob == null || "AVAILABLE".equals(blob.getAvailability()); }

    private ExactBlob readBlob(GitHubInstallationTokenProvider.RepositoryAccess access, BlobMetadata metadata, String path) {
        if (!available(metadata)) return new ExactBlob(path, metadata.getBlobSha(), null, metadata.getByteSize(), metadata.getAvailability());
        return github.readBlobBySha(access, metadata.getBlobSha(), path);
    }

    private static void requireBlob(String expected, BlobMetadata blob) {
        if (blob == null || blob.getBlobSha() == null || !expected.equalsIgnoreCase(blob.getBlobSha())) throw invalid();
    }

    private static boolean sha(String value) { return value != null && value.matches("(?i)(?!0{40}$)[0-9a-f]{40}"); }

    private static boolean matches(ChangedFile file, Request request) {
        String before = "added".equals(file.status()) ? null : "renamed".equals(file.status()) ? file.previousPath() : file.path();
        String after = "removed".equals(file.status()) ? null : file.path();
        return (request.beforePath() == null || request.beforePath().equals(before))
                && (request.afterPath() == null || request.afterPath().equals(after));
    }

    private static SourceApiException invalid() { return new SourceApiException(SourceApiError.INVALID_REQUEST); }
}
