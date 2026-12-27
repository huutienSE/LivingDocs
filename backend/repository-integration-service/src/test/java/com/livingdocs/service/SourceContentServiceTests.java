package com.livingdocs.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.livingdocs.client.GitHubInstallationTokenProvider;
import com.livingdocs.client.GitHubInstallationTokenProvider.RepositoryAccess;
import com.livingdocs.client.GitHubSourceClient;
import com.livingdocs.client.GitHubSourceClient.BlobMetadata;
import com.livingdocs.config.SourceRequestProperties;
import com.livingdocs.dto.request.SourceContentHttpRequest.Mode;
import com.livingdocs.entity.SourceTargetHeadEntity;
import com.livingdocs.exception.SourceApiError;
import com.livingdocs.exception.SourceApiException;
import com.livingdocs.model.SourceConnection;
import com.livingdocs.model.SourceScope;
import com.livingdocs.model.TargetKind;
import com.livingdocs.repository.JpaConnectionLookup;
import com.livingdocs.repository.JpaConnectionLookup.TargetContext;
import com.livingdocs.service.SourceContentService.Request;
import com.livingdocs.service.impl.SourceContentServiceImpl;
import com.livingdocs.service.impl.SourceRequestExecutor;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SourceContentServiceTests {
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID REPO = UUID.randomUUID();
    private static final SourceScope SCOPE = new SourceScope(TENANT, WORKSPACE);
    private static final String SHA = "a".repeat(40);
    private static final String BLOB = "b".repeat(40);

    private SourceResolveService resolver;
    private JpaConnectionLookup connections;
    private GitHubInstallationTokenProvider tokens;
    private GitHubSourceClient github;
    private SourceContentServiceImpl service;

    @BeforeEach
    void setUp() {
        resolver = mock(SourceResolveService.class);
        connections = mock(JpaConnectionLookup.class);
        tokens = mock(GitHubInstallationTokenProvider.class);
        github = mock(GitHubSourceClient.class);
        service = new SourceContentServiceImpl(resolver, connections, tokens, github,
                new SourceRequestExecutor(new SourceRequestProperties(SourceRequestProperties.DEFAULT_TIMEOUT), 10));
    }

    @Test
    void inspectPathsReturnsCompleteAndPartialAvailabilityWithoutCallingResolver() {
        var ctx = mock(TargetContext.class);
        when(ctx.isAllowed()).thenReturn(true);
        when(ctx.getConnection()).thenReturn(new SourceConnection(SCOPE, REPO, "v1:1:1", true));
        when(ctx.getExternalRepoId()).thenReturn("100");
        when(ctx.getInstallationRef()).thenReturn("42");
        when(ctx.getCredentialRef()).thenReturn("test.pem");
        when(ctx.getObservedHead()).thenReturn(null);
        when(connections.findTarget(SCOPE, REPO, TargetKind.BRANCH, "refs/heads/main"))
                .thenReturn(Optional.of(ctx));

        var ghAccess = mock(RepositoryAccess.class);
        when(tokens.openRepository(SCOPE, "42", "100", "test.pem", "v1:1:1")).thenReturn(ghAccess);
        when(github.inspectBlob(ghAccess, SHA, "src/App.java"))
                .thenReturn(new BlobMetadata(BLOB, 128L, "AVAILABLE"));
        when(github.inspectBlob(ghAccess, SHA, "src/Missing.java"))
                .thenReturn(new BlobMetadata(null, null, "MISSING"));

        var partial = service.read(SCOPE, new Request(REPO, TargetKind.BRANCH, "refs/heads/main", SHA,
                null, Mode.INSPECT_PATHS, 0, 50, null, null, null, null, null, null, null,
                List.of("src/App.java", "src/Missing.java")));
        assertEquals("PARTIAL", partial.getCompleteness());
        assertEquals(2, partial.getInspectedPaths().size());
        assertEquals("AVAILABLE", partial.getInspectedPaths().get(0).getAvailability());
        assertEquals(BLOB, partial.getInspectedPaths().get(0).getBlobSha());
        assertEquals("MISSING", partial.getInspectedPaths().get(1).getAvailability());
        assertEquals("0".repeat(64), partial.getSnapshotFingerprint());

        var observed = mock(SourceTargetHeadEntity.class);
        when(observed.getSourceRepositoryId()).thenReturn("100");
        when(observed.getSourceRevision()).thenReturn(3L);
        when(observed.getSnapshotFingerprint()).thenReturn("f".repeat(64));
        when(ctx.getObservedHead()).thenReturn(observed);

        var complete = service.read(SCOPE, new Request(REPO, TargetKind.BRANCH, "refs/heads/main", SHA,
                null, Mode.INSPECT_PATHS, 0, 50, null, null, null, null, null, null, null,
                List.of("src/App.java")));
        assertEquals("COMPLETE", complete.getCompleteness());
        assertEquals(3L, complete.getTargetGeneration());
        assertEquals("f".repeat(64), complete.getSnapshotFingerprint());
        verifyNoInteractions(resolver);
    }

    @Test
    void inspectPathsRejectsInvalidRequestsAndUntrackedTargets() {
        var emptyPaths = assertThrows(SourceApiException.class, () -> service.read(SCOPE, new Request(
                REPO, TargetKind.BRANCH, "refs/heads/main", SHA, null, Mode.INSPECT_PATHS,
                0, 50, null, null, null, null, null, null, null, List.of())));
        assertEquals(SourceApiError.INVALID_REQUEST, emptyPaths.getError());

        var traversal = assertThrows(SourceApiException.class, () -> service.read(SCOPE, new Request(
                REPO, TargetKind.BRANCH, "refs/heads/main", SHA, null, Mode.INSPECT_PATHS,
                0, 50, null, null, null, null, null, null, null, List.of("../escape.java"))));
        assertEquals(SourceApiError.INVALID_REQUEST, traversal.getError());

        when(connections.findTarget(any(), any(), any(), any())).thenReturn(Optional.empty());
        var unknown = assertThrows(SourceApiException.class, () -> service.read(SCOPE, new Request(
                REPO, TargetKind.BRANCH, "refs/heads/untracked", SHA, null, Mode.INSPECT_PATHS,
                0, 50, null, null, null, null, null, null, null, List.of("src/App.java"))));
        assertEquals(SourceApiError.UNKNOWN_REF, unknown.getError());
    }

    @Test
    void dependencyReadRejectsUnboundedOrNonSourcePathsBeforeContactingGitHub() {
        for (var paths : List.of(List.of("../escape.js"), List.of("src/.private/config.js"),
                List.of("src/safe.js", "src/other.js"), List.of("src/.env"))) {
            var request = new Request(REPO, TargetKind.BRANCH, "refs/heads/main", SHA, BLOB,
                    Mode.DEPENDENCY_FILE, 0, 1, null, null, 2L, "v1:1:1", "f".repeat(64),
                    null, null, paths, "src/Screen.jsx");
            var rejection = assertThrows(SourceApiException.class, () -> service.read(SCOPE, request));
            assertEquals(SourceApiError.INVALID_REQUEST, rejection.getError());
        }
        verifyNoInteractions(resolver, connections, github);
    }
}
