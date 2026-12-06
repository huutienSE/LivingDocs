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

    record Result(UUID repositoryConnectionId, TargetKind targetKind, String targetRef, String headSha,
                  String sourceRepositoryId, String configRevision, String baseRef,
                  String baseSha, String mergeBaseSha, long targetGeneration, String completeness,
                  int page, int size, int totalFiles, boolean hasMore, String snapshotFingerprint, List<ManifestFile> files,
                  ExactBlob before, ExactBlob after) {}

    @lombok.Value
    class ManifestFile {
        private final String path;
        private final String previousPath;
        private final String status;
        private final BlobMetadata baseBlob;
        private final BlobMetadata headBlob;
    }
}
