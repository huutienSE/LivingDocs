package com.livingdocs.document.security;

import com.livingdocs.document.entity.DocumentContentRevisionEntity;
import com.livingdocs.document.entity.DocumentVersionEntity;
import com.livingdocs.document.exception.ProvenanceIncompleteException;
import com.livingdocs.document.model.*;
import com.livingdocs.document.model.DocumentCandidateOperation.Scope;
import com.livingdocs.document.repository.DocumentCandidateRepository;
import com.livingdocs.document.repository.DocumentContentRevisionJpaRepository;
import com.livingdocs.document.repository.DocumentVersionJpaRepository;
import com.livingdocs.document.repository.DocumentVersionRepository;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component @RequiredArgsConstructor @Transactional(propagation = Propagation.MANDATORY)
public class ContentProvenanceGuard {
    private final DocumentContentRevisionJpaRepository contents;
    private final DocumentVersionJpaRepository versions;
    private final DocumentVersionRepository scopedVersions;
    private final DocumentCandidateRepository candidates;

    public DocumentContentRevisionEntity requireComplete(UUID tenant, UUID version, boolean finalApproval) {
        var initial = versions.findById(version).filter(row -> tenant.equals(row.getTenantId()))
                .orElseThrow(ProvenanceIncompleteException::new);
        var history = contents.findByTenantIdAndVersionIdOrderByRevisionNoAsc(tenant, version);
        if (history.isEmpty() || initial.getOrigin() == ContentOrigin.UNVERIFIED
                || initial.getOrigin() != history.getFirst().getOrigin()) throw new ProvenanceIncompleteException();
        UUID previous = null;
        int sequence = 1;
        for (var revision : history) {
            try {
                if (!revision.isProvenanceVerified() || revision.getRevisionNo() != sequence++
                        || !Objects.equals(previous, revision.getPredecessorId())
                        || !ContentHash.ALGORITHM.equals(revision.getHashAlgorithm())
                        || !ContentHash.digest(revision.getContentFormat(), revision.getContent()).equals(revision.getContentHash())) {
                    throw new ProvenanceIncompleteException();
                }
                attribution(initial, revision).validate();
                if (finalApproval && revision.getOrigin() == ContentOrigin.EXTERNAL_GIT_IMPORT && !revision.isIdentityVerified()) {
                    throw new ProvenanceIncompleteException();
                }
            } catch (IllegalArgumentException invalid) {
                throw new ProvenanceIncompleteException();
            }
            previous = revision.getId();
        }
        return history.getLast();
    }

    private RevisionAttribution attribution(DocumentVersionEntity version, DocumentContentRevisionEntity revision) {
        if (revision.getOrigin() != ContentOrigin.AI_GENERATED || revision.getInitiatedByIdentityId() != null) {
            return new RevisionAttribution(revision.getOrigin(), revision.getActorKind(), revision.getActorRef(),
                    revision.getInitiatedByIdentityId(), revision.getHumanContributors(), revision.getProvenanceEvidence(),
                    revision.isIdentityVerified());
        }
        if (revision.getRevisionNo() != 1 || version.getInitiatedByIdentityId() != null
                || revision.getActorKind() != ContentActorKind.AI_EXECUTION || revision.isIdentityVerified()
                || revision.getHumanContributors() == null || !revision.getHumanContributors().isEmpty()
                || revision.getActorRef() == null || !revision.getActorRef().equals(version.getCreatorActorRef())
                || revision.getProvenanceEvidence() == null) throw new ProvenanceIncompleteException();

        var execution = UUID.fromString(revision.getActorRef());
        var publishedBase = revision.getProvenanceEvidence().get("publishedBase");
        var scoped = scopedVersions.find(version.getId(), version.getTenantId(), false)
                .orElseThrow(ProvenanceIncompleteException::new);
        if (scoped.repositoryConnectionId() == null || publishedBase == null) throw new ProvenanceIncompleteException();
        var scope = new Scope(scoped.tenantId(), scoped.workspaceId(), scoped.repositoryConnectionId());
        if (!candidates.confirmsAttribution(scope, scoped, execution, UUID.fromString(publishedBase))) {
            throw new ProvenanceIncompleteException();
        }
        return RevisionAttribution.automaticCandidate(execution, revision.getProvenanceEvidence());
    }
}
