package com.livingdocs.service;

import com.livingdocs.client.GitHubSourceClient.ChangedFile;
import com.livingdocs.client.GitHubSourceClient.ExactBlob;
import com.livingdocs.dto.request.SourceContentHttpRequest.Mode;
import com.livingdocs.model.SourceScope;
import com.livingdocs.model.TargetKind;
import java.util.List;
import java.util.UUID;

public interface SourceContentService {
    Result read(SourceScope scope, Request request);

    record Request(UUID repositoryConnectionId, TargetKind targetKind, String targetRef, String headSha,
                   String baseSha, Mode mode, int page, int size, String beforePath, String afterPath) {}

    record Result(UUID repositoryConnectionId, TargetKind targetKind, String targetRef, String headSha,
                  String sourceRepositoryId, String configRevision, String baseRef,
                  String baseSha, String mergeBaseSha, long targetGeneration, String completeness,
                  int page, int size, int totalFiles, List<ChangedFile> files,
                  ExactBlob before, ExactBlob after) {}
}
