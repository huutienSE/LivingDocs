package com.livingdocs.service;

import com.livingdocs.client.GitHubSourceClient.ChangedFile;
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
                   String beforeBlobSha, String afterBlobSha) {}

    @lombok.Value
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
    }

    @lombok.Value
    class ManifestFile {
        private final String path;
        private final String previousPath;
        private final String status;
        private final BlobMetadata baseBlob;
        private final BlobMetadata headBlob;
    }
}
