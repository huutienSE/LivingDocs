package com.livingdocs.analysis.model;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Expected C1 authority, with the comparison merge base obtained separately from S02. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record RepositoryEventAuthority(long bindingRevision, long policyRevision, long targetGeneration,
                                       String providerRepositoryId, String sourceRepositoryId,
                                       String prBaseRef, String prBaseSha, String prMergeBaseSha) {

    public RepositoryEventAuthority withMergeBase(String mergeBase) {
        return new RepositoryEventAuthority(bindingRevision, policyRevision, targetGeneration,
                providerRepositoryId, sourceRepositoryId, prBaseRef, prBaseSha, mergeBase);
    }
}
