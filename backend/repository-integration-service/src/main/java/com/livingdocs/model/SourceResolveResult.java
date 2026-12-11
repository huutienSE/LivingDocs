package com.livingdocs.model;

import java.util.UUID;
import lombok.Value;
import lombok.experimental.Accessors;

/** Kết quả nghiệp vụ tra SHA. CURRENT biểu diễn đầu nguồn đã ghi thành công vào V3. */
@Value
@Accessors(fluent = true)
public class SourceResolveResult {
    private final SourceScope scope;
    private final UUID repositoryConnectionId;
    private final TargetKind targetKind;
    private final String targetRef;
    private final ValidationReason reason;
    private final String resolvedSha;
    private final String configRevision;
    private final String sourceRevision;
    private final Long targetGeneration;
    private final String sourceRepositoryId;
    private final String baseRef;
    private final String baseSha;
    private final String targetState;
    private final String baseRepositoryId;
    private final String headRef;
    private final String mergeBaseSha;
    private final String snapshotFingerprint;

    public SourceResolveResult(SourceScope scope, UUID repositoryConnectionId, TargetKind targetKind, String targetRef,
            ValidationReason reason, String resolvedSha, String configRevision, String sourceRevision, Long targetGeneration,
            String sourceRepositoryId, String baseRef, String baseSha) {
        this(scope, repositoryConnectionId, targetKind, targetRef, reason, resolvedSha, configRevision, sourceRevision,
                targetGeneration, sourceRepositoryId, baseRef, baseSha, resolvedSha == null ? null : "PRESENT",
                null, null, null, null);
    }

    public SourceResolveResult(SourceScope scope, UUID repositoryConnectionId, TargetKind targetKind, String targetRef,
            ValidationReason reason, String resolvedSha, String configRevision, String sourceRevision, Long targetGeneration,
            String sourceRepositoryId, String baseRef, String baseSha, String targetState, String baseRepositoryId,
            String headRef, String mergeBaseSha, String snapshotFingerprint) {
        this.scope = scope;
        this.repositoryConnectionId = repositoryConnectionId;
        this.targetKind = targetKind;
        this.targetRef = targetRef;
        this.reason = reason;
        this.resolvedSha = resolvedSha;
        this.configRevision = configRevision;
        this.sourceRevision = sourceRevision;
        this.targetGeneration = targetGeneration;
        this.sourceRepositoryId = sourceRepositoryId;
        this.baseRef = baseRef;
        this.baseSha = baseSha;
        this.targetState = targetState;
        this.baseRepositoryId = baseRepositoryId;
        this.headRef = headRef;
        this.mergeBaseSha = mergeBaseSha;
        this.snapshotFingerprint = snapshotFingerprint;
    }
}
