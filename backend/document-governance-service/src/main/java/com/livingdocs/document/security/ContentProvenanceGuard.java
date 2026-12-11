package com.livingdocs.document.security;

import com.livingdocs.document.entity.DocumentContentRevisionEntity;
import com.livingdocs.document.exception.ProvenanceIncompleteException;
import com.livingdocs.document.model.*;
import com.livingdocs.document.repository.DocumentContentRevisionJpaRepository;
import com.livingdocs.document.repository.DocumentVersionJpaRepository;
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
                new RevisionAttribution(revision.getOrigin(), revision.getActorKind(), revision.getActorRef(),
                        revision.getInitiatedByIdentityId(), revision.getHumanContributors(), revision.getProvenanceEvidence(),
                        revision.isIdentityVerified()).validate();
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
}
