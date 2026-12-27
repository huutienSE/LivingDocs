package com.livingdocs.service;

import com.livingdocs.client.GitHubSourceClient.ExactBlob;
import com.livingdocs.client.GitHubSourceClient.BlobMetadata;
import com.livingdocs.dto.request.SourceContentHttpRequest.Mode;
import com.livingdocs.model.SourceScope;
import com.livingdocs.model.TargetKind;
import java.util.List;
import java.util.UUID;

public interface SourceContentService {
    Result read(SourceScope scope, Request request);

    record Request(UUID repositoryConnectionId, TargetKind targetKind, String targetRef, String headSha,
                   String baseSha, Mode mode, int page, int size, String beforePath, String afterPath,
                   Long targetGeneration, String configRevision, String snapshotFingerprint,
                   String beforeBlobSha, String afterBlobSha, List<String> paths, String dependencyAnchorPath) {
        public Request(UUID repositoryConnectionId, TargetKind targetKind, String targetRef, String headSha,
                       String baseSha, Mode mode, int page, int size, String beforePath, String afterPath,
                       Long targetGeneration, String configRevision, String snapshotFingerprint,
                       String beforeBlobSha, String afterBlobSha, List<String> paths) {
            this(repositoryConnectionId, targetKind, targetRef, headSha, baseSha, mode, page, size,
                    beforePath, afterPath, targetGeneration, configRevision, snapshotFingerprint,
                    beforeBlobSha, afterBlobSha, paths, null);
        }
        public Request(UUID repositoryConnectionId, TargetKind targetKind, String targetRef, String headSha,
                       String baseSha, Mode mode, int page, int size, String beforePath, String afterPath,
                       Long targetGeneration, String configRevision, String snapshotFingerprint,
                       String beforeBlobSha, String afterBlobSha) {
            this(repositoryConnectionId, targetKind, targetRef, headSha, baseSha, mode, page, size,
                    beforePath, afterPath, targetGeneration, configRevision, snapshotFingerprint,
                    beforeBlobSha, afterBlobSha, null);
        }
    }

    @lombok.Value
    @lombok.AllArgsConstructor
    class Result {
        private final UUID repositoryConnectionId;
        private final TargetKind targetKind;
        private final String targetRef;
        private final String headSha;
        private final String sourceRepositoryId;
        private final String configRevision;
        private final String baseRef;
        private final String baseSha;
        private final String mergeBaseSha;
        private final long targetGeneration;
        private final String completeness;
        private final int page;
        private final int size;
        private final int totalFiles;
        private final boolean hasMore;
        private final String snapshotFingerprint;
        private final List<ManifestFile> files;
        private final ExactBlob before;
        private final ExactBlob after;
        private final List<InspectedPath> inspectedPaths;

        public Result(UUID repositoryConnectionId, TargetKind targetKind, String targetRef, String headSha,
                      String sourceRepositoryId, String configRevision, String baseRef, String baseSha,
                      String mergeBaseSha, long targetGeneration, String completeness, int page, int size,
                      int totalFiles, boolean hasMore, String snapshotFingerprint, List<ManifestFile> files,
                      ExactBlob before, ExactBlob after) {
            this(repositoryConnectionId, targetKind, targetRef, headSha, sourceRepositoryId, configRevision,
                    baseRef, baseSha, mergeBaseSha, targetGeneration, completeness, page, size, totalFiles,
                    hasMore, snapshotFingerprint, files, before, after, List.of());
        }
    }

    @lombok.Value
    class ManifestFile {
        private final String path;
        private final String previousPath;
        private final String status;
        private final BlobMetadata baseBlob;
        private final BlobMetadata headBlob;
    }

    @lombok.Value
    class InspectedPath {
        private final String path;
        private final String availability;
        private final String blobSha;
        private final Long byteSize;
    }
}
