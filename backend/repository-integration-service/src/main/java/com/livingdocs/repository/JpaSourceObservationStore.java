package com.livingdocs.repository;

import com.livingdocs.entity.SourceTargetHeadEntity;
import com.livingdocs.entity.SourceTargetKey;
import com.livingdocs.model.SourceValidationRequest.EventAuthority;
import com.livingdocs.model.TargetKind;
import java.time.Instant;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;

/** Giao dịch B sau khi S02 đã đọc GitHub. */
@Repository
@RequiredArgsConstructor
public class JpaSourceObservationStore {
    private final SourceObservationCore core;
    private final EffectiveTriggerPolicyStore policies;

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.REPEATABLE_READ)
    public WriteResult writeEventObservation(SourceTargetKey target, String authorityId, String configRevision,
                                             long expectedVersion, Observation observation, Instant identityExpiresAt,
                                             Long bindingRevision, EventAuthority event) {
        if (!Objects.equals(bindingRevision, event.bindingRevision())
                || !Objects.equals(authorityId, event.providerRepositoryId())) {
            return new WriteResult(Outcome.CONFIG_CHANGED, null);
        }
        WriteResult result = core.writeObservation(target, authorityId, configRevision, expectedVersion,
                observation, identityExpiresAt, bindingRevision);
        if (result.getOutcome() != Outcome.ACCEPTED) return result;
        var head = result.getHead();
        if (head.getHeadState() == SourceTargetHeadEntity.HeadState.ABSENT) return result;

        var policy = policies.readInTransaction(target.getTenantId(), target.getWorkspaceId(), target.getRepositoryConnectionId());
        if (policy.revision() != event.policyRevision()
                || (event.automaticDraftRequired() && !(policy.commitAutomation() && policy.mergeAutomation()))
                || head.getSourceRevision() != event.targetGeneration()
                || !Objects.equals(observation.sourceRepositoryId, event.sourceRepositoryId())
                || (target.getTargetKind() == TargetKind.PR && (!Objects.equals(observation.baseRef, event.prBaseRef())
                    || !Objects.equals(observation.baseSha, event.prBaseSha())
                    || !Objects.equals(observation.mergeBaseSha, event.prMergeBaseSha())))) {
            return new WriteResult(Outcome.CONFIG_CHANGED, null);
        }
        return result;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public WriteResult writeObservation(SourceTargetKey target, String authorityId, String expectedConfigRevision,
                                        long expectedVersion, Observation observation, Instant identityExpiresAt) {
        return writeObservation(target, authorityId, expectedConfigRevision, expectedVersion, observation, identityExpiresAt, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public WriteResult writeObservation(SourceTargetKey target, String authorityId, String expectedConfigRevision,
                                        long expectedVersion, Observation observation, Instant identityExpiresAt, Long bindingRevision) {
        return core.writeObservation(target, authorityId, expectedConfigRevision, expectedVersion, observation, identityExpiresAt, bindingRevision);
    }

    public enum Outcome {
        ACCEPTED, UNKNOWN_CONNECTION, CONNECTION_INACTIVE, CONFIG_CHANGED, UNKNOWN_REF, OBSERVATION_CONFLICT
    }

    @Getter
    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    public static final class WriteResult {
        private final Outcome outcome;
        private final SourceTargetHeadEntity head;
    }

    @RequiredArgsConstructor(access = AccessLevel.PACKAGE)
    public static final class Observation {
        final SourceTargetHeadEntity.HeadState state;
        final String sourceRepositoryId;
        final String sha;
        final String baseRef;
        final String baseSha;
        final String headRef;
        final String mergeBaseSha;
        public static Observation present(String sourceRepositoryId, String sha) {
            return new Observation(SourceTargetHeadEntity.HeadState.PRESENT, Objects.requireNonNull(sourceRepositoryId),
                    Objects.requireNonNull(sha), null, null, null, null);
        }

        public static Observation present(String sourceRepositoryId, String sha, String baseRef, String baseSha) {
            return new Observation(SourceTargetHeadEntity.HeadState.PRESENT, Objects.requireNonNull(sourceRepositoryId),
                    Objects.requireNonNull(sha), baseRef, baseSha, null, null);
        }

        public static Observation present(String sourceRepositoryId, String sha, String baseRef, String baseSha,
                                          String headRef, String mergeBaseSha) {
            return new Observation(SourceTargetHeadEntity.HeadState.PRESENT, Objects.requireNonNull(sourceRepositoryId),
                    Objects.requireNonNull(sha), baseRef, baseSha, headRef, mergeBaseSha);
        }

        public static Observation absent() {
            return new Observation(SourceTargetHeadEntity.HeadState.ABSENT, null, null, null, null, null, null);
        }
    }
}
