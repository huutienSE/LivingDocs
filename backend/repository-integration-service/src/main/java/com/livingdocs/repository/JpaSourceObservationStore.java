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
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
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
    private static final String CONNECTION_KEY = """
            tenant_id = :tenant and workspace_id = :workspace and repository_connection_id = :connection
            """;
    private static final String TARGET_KEY = CONNECTION_KEY + " and target_kind = :kind and target_ref = :ref";
    private static final String FIND_GITHUB_ID = """
            select github_connection_id from repository.repository_connections where
            """ + CONNECTION_KEY;
    private static final String INSERT_HEAD = """
            insert into repository.source_target_heads
                (tenant_id, workspace_id, repository_connection_id, target_kind, target_ref, authority_repository_id,
                 head_state, source_repository_id, head_sha, observation_version, source_revision,
                 base_ref, base_sha, config_revision, head_ref, merge_base_sha, snapshot_fingerprint)
            values (:tenant, :workspace, :connection, :kind, :ref, :authority, :state, :source, :sha, 1, 1,
                    :baseRef, :baseSha, :config, :headRef, :mergeBase, :fingerprint)
            on conflict on constraint pk_source_target_heads do nothing
            """;
    private static final String UPDATE_HEAD = """
            update repository.source_target_heads set
                source_revision = source_revision + case
                    when snapshot_fingerprint is distinct from :fingerprint then 1 else 0 end,
                observation_version = observation_version + 1,
                head_state = :state, source_repository_id = :source, head_sha = :sha,
                base_ref = :baseRef, base_sha = :baseSha, config_revision = :config,
                head_ref = :headRef, merge_base_sha = :mergeBase, snapshot_fingerprint = :fingerprint,
                observed_at = statement_timestamp()
            where authority_repository_id = :authority and observation_version = :expected and
            """ + TARGET_KEY;

    private final EntityManager entityManager;
    private final JpaConnectionLookup connections;
    private final SourceTargetHeadRepository heads;

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public WriteResult writeObservation(SourceTargetKey target, String authorityId, String expectedConfigRevision,
                                        long expectedVersion, Observation observation, Instant identityExpiresAt) {
        return writeObservation(target, authorityId, expectedConfigRevision, expectedVersion, observation, identityExpiresAt, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public WriteResult writeObservation(SourceTargetKey target, String authorityId, String expectedConfigRevision,
                                        long expectedVersion, Observation observation, Instant identityExpiresAt, Long bindingRevision) {
        if (expectedVersion < 0) {
            throw new IllegalArgumentException("Observation version must be non-negative");
        }
        Objects.requireNonNull(observation);
        SourceScope.requireActiveIdentity(identityExpiresAt, Clock.systemUTC());
        SourceRequestDeadline.check();
        Outcome access = lockAndCheckTarget(target, authorityId, expectedConfigRevision, observation, bindingRevision);
        SourceScope.requireActiveIdentity(identityExpiresAt, Clock.systemUTC());
        if (access != Outcome.ACCEPTED) {
            return rejected(access);
        }

        SourceRequestDatabase.constrain(entityManager);
        Query mutation = bindTarget(entityManager.createNativeQuery(expectedVersion == 0 ? INSERT_HEAD : UPDATE_HEAD), target)
                .setParameter("authority", authorityId)
                .setParameter("state", observation.state.name())
                .setParameter("source", observation.sourceRepositoryId)
                .setParameter("sha", observation.sha)
                .setParameter("baseRef", observation.baseRef)
                .setParameter("baseSha", observation.baseSha)
                .setParameter("headRef", observation.headRef)
                .setParameter("mergeBase", observation.mergeBaseSha)
                .setParameter("fingerprint", fingerprint(target, authorityId, observation))
                .setParameter("config", expectedConfigRevision);
        if (expectedVersion != 0) {
            mutation.setParameter("expected", expectedVersion);
        }
        int changed = mutation.executeUpdate();
        SourceRequestDeadline.check();
        if (changed != 1) {
            return rejected(Outcome.OBSERVATION_CONFLICT);
        }

        SourceTargetHeadEntity head = heads.findByTargetAndAuthorityRepositoryId(target, authorityId)
                .orElseThrow(JpaSourceObservationStore::unavailable);
        SourceScope.requireActiveIdentity(identityExpiresAt, Clock.systemUTC());
        SourceRequestDeadline.check();
        return new WriteResult(Outcome.ACCEPTED, head);
    }

    private Outcome lockAndCheckTarget(SourceTargetKey target, String authorityId, String expectedConfigRevision,
                                       Observation observation, Long bindingRevision) {
        Objects.requireNonNull(authorityId);
        Objects.requireNonNull(expectedConfigRevision);
        connections.bindTenant(target.getTenantId());
        List<?> initial = bindConnection(entityManager.createNativeQuery(FIND_GITHUB_ID), target).getResultList();
        if (initial.isEmpty()) {
            return Outcome.UNKNOWN_CONNECTION;
        }
        UUID githubId = (UUID) initial.getFirst();

        // Giữ thứ tự GitHub → kết nối kho. Đọc lại liên kết sau khi khóa hàng kho.
        boolean githubLocked = !entityManager.createNativeQuery("""
                select github_connection_id from repository.github_connections
                where tenant_id = :tenant and github_connection_id = :github for no key update
                """).setParameter("tenant", target.getTenantId()).setParameter("github", githubId).getResultList().isEmpty();
        SourceRequestDatabase.constrain(entityManager);
        List<?> locked = bindConnection(entityManager.createNativeQuery(FIND_GITHUB_ID + " for no key update"), target)
                .getResultList();
        if (locked.isEmpty()) {
            return Outcome.UNKNOWN_CONNECTION;
        }
        if (!githubLocked || !githubId.equals(locked.getFirst())) {
            return Outcome.CONFIG_CHANGED;
        }

        SourceRequestDatabase.constrain(entityManager);
        var current = connections.findForWrite(target, bindingRevision).orElseThrow(JpaSourceObservationStore::unavailable);
        if (!current.getConnection().active()) {
            return Outcome.CONNECTION_INACTIVE;
        }
        String revision = current.getConnection().configRevision();
        if (revision == null) {
            throw unavailable();
        }
        if (!expectedConfigRevision.equals(revision)) {
            return Outcome.CONFIG_CHANGED;
        }
        if (!current.isAllowed()) {
            return Outcome.UNKNOWN_REF;
        }
        if (target.getTargetKind() == com.livingdocs.model.TargetKind.PR && observation.baseRef != null
                && !connections.findForWrite(new SourceTargetKey(
                        new SourceScope(target.getTenantId(), target.getWorkspaceId()),
                        target.getRepositoryConnectionId(), com.livingdocs.model.TargetKind.BRANCH,
                        observation.baseRef), bindingRevision).map(JpaConnectionLookup.TargetContext::isAllowed).orElse(false)) {
            return Outcome.UNKNOWN_REF;
        }
        return authorityId.equals(current.getExternalRepoId()) ? Outcome.ACCEPTED : Outcome.CONFIG_CHANGED;
    }

    private static Query bindConnection(Query query, SourceTargetKey target) {
        return query.setParameter("tenant", target.getTenantId()).setParameter("workspace", target.getWorkspaceId())
                .setParameter("connection", target.getRepositoryConnectionId());
    }

    private static Query bindTarget(Query query, SourceTargetKey target) {
        return bindConnection(query, target).setParameter("kind", target.getTargetKind().name())
                .setParameter("ref", target.getTargetRef());
    }

    private static WriteResult rejected(Outcome outcome) {
        return new WriteResult(outcome, null);
    }

    private static SourceApiException unavailable() {
        return SourceApiException.unavailable(UnavailableReason.STORED_OBSERVATION_UNVERIFIED);
    }

    public enum Outcome {
        ACCEPTED, UNKNOWN_CONNECTION, CONNECTION_INACTIVE, CONFIG_CHANGED, UNKNOWN_REF, OBSERVATION_CONFLICT
    }

    @Getter
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class WriteResult {
        private final Outcome outcome;
        private final SourceTargetHeadEntity head;
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class Observation {
        private final SourceTargetHeadEntity.HeadState state;
        private final String sourceRepositoryId;
        private final String sha;
        private final String baseRef;
        private final String baseSha;
        private final String headRef;
        private final String mergeBaseSha;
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

    private static String fingerprint(SourceTargetKey target, String authority, Observation observation) {
        try {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            // Length framing preserves exact ref identities and distinguishes a missing fact from an empty one.
            for (String fact : new String[]{"LD-SOURCE-v1", target.getTenantId().toString(), target.getWorkspaceId().toString(),
                    target.getRepositoryConnectionId().toString(), target.getTargetKind().name(), target.getTargetRef(),
                    authority, observation.state.name(), observation.sourceRepositoryId, observation.sha,
                    observation.baseRef, observation.baseSha, observation.headRef, observation.mergeBaseSha}) {
                byte[] bytes = fact == null ? null : fact.getBytes(StandardCharsets.UTF_8);
                hash.update(ByteBuffer.allocate(4).putInt(bytes == null ? -1 : bytes.length).array());
                if (bytes != null) hash.update(bytes);
            }
            return HexFormat.of().formatHex(hash.digest());
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is required", unavailable);
        }
    }
}
