package com.livingdocs.model;

import java.util.UUID;
import lombok.Value;
import lombok.experimental.Accessors;

/** Nguồn và phiên bản kỳ vọng đã gắn với tài liệu. */
@Value
@lombok.AllArgsConstructor
@Accessors(fluent = true)
public class SourceValidationRequest {
    private final UUID repositoryConnectionId;
    private final TargetKind targetKind;
    private final String targetRef;
    private final String expectedHeadSha;
    private final String expectedConfigRevision;
    private final EventAuthority eventAuthority;

    public SourceValidationRequest(UUID repositoryConnectionId, TargetKind targetKind, String targetRef,
                                   String expectedHeadSha, String expectedConfigRevision) {
        this(repositoryConnectionId, targetKind, targetRef, expectedHeadSha, expectedConfigRevision, null);
    }

    public record EventAuthority(long bindingRevision, long policyRevision, long targetGeneration,
                                 String providerRepositoryId, String sourceRepositoryId,
                                 String prBaseRef, String prBaseSha, String prMergeBaseSha,
                                 boolean automaticDraftRequired) {
        public EventAuthority(long bindingRevision, long policyRevision, long targetGeneration,
                              String providerRepositoryId, String sourceRepositoryId,
                              String prBaseRef, String prBaseSha, String prMergeBaseSha) {
            this(bindingRevision, policyRevision, targetGeneration, providerRepositoryId, sourceRepositoryId,
                    prBaseRef, prBaseSha, prMergeBaseSha, false);
        }
    }

}

