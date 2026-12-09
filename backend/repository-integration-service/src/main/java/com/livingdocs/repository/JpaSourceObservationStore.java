package com.livingdocs.repository;

import com.livingdocs.entity.SourceTargetHeadEntity;
import com.livingdocs.entity.SourceTargetKey;
import com.livingdocs.exception.SourceApiException;
import com.livingdocs.exception.SourceApiException.UnavailableReason;
import com.livingdocs.model.SourceRequestDeadline;
import com.livingdocs.model.SourceScope;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Giao dịch B sau khi S02 đã đọc GitHub. */
@Repository
@RequiredArgsConstructor
public class JpaSourceObservationStore {
    private final SourceObservationCore core;
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public WriteResult writeObservation(SourceTargetKey target, String authorityId, String expectedConfigRevision,
                                        long expectedVersion, Observation observation, Instant identityExpiresAt) {
        return core.writeObservation(target,authorityId,expectedConfigRevision,expectedVersion,observation,identityExpiresAt);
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
        public static Observation present(String sourceRepositoryId, String sha) {
            return new Observation(SourceTargetHeadEntity.HeadState.PRESENT, Objects.requireNonNull(sourceRepositoryId),
                    Objects.requireNonNull(sha), null, null);
        }

        public static Observation present(String sourceRepositoryId, String sha, String baseRef, String baseSha) {
            return new Observation(SourceTargetHeadEntity.HeadState.PRESENT, Objects.requireNonNull(sourceRepositoryId),
                    Objects.requireNonNull(sha), baseRef, baseSha);
        }

        public static Observation absent() {
            return new Observation(SourceTargetHeadEntity.HeadState.ABSENT, null, null, null, null);
        }
    }
}
