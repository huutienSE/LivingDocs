package com.livingdocs.repository;

import com.livingdocs.config.OutboxRelayProperties;
import com.livingdocs.model.RepositoryConnectionStatus;
import com.livingdocs.model.TargetKind;
import com.livingdocs.repository.JpaSourceObservationStore.Outcome;
import com.livingdocs.webhook.C1OutboxEvent;
import com.livingdocs.webhook.C1RepositoryEventFactory;
import com.livingdocs.webhook.WebhookFoundation.Proposal;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Per-tenant transactional store that locks connections in canonical order,
 * deduplicates deliveries, verifies binding/policy fences, calls
 * SourceObservationCore, and persists occurrences + immutable outbox rows.
 */
@Repository
@RequiredArgsConstructor
@EnableConfigurationProperties(OutboxRelayProperties.class)
public class WebhookAdmissionStore {
    private final EntityManager em;
    private final SourceObservationCore observationCore;
    private final EffectiveTriggerPolicyStore policyStore;
    private final C1RepositoryEventFactory eventFactory;
    private final OutboxRelayProperties outboxProperties;
    private final JsonMapper json;

    public record TenantAdmissionResult(int acceptedCount, boolean sawDuplicate) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public TenantAdmissionResult admitTenant(
            UUID tenantId,
            String deliveryKey,
            String eventType,
            UUID correlationId,
            List<Proposal> proposals) {
        Objects.requireNonNull(tenantId, "tenantId required");
        Objects.requireNonNull(correlationId, "correlationId required");
        if (deliveryKey == null || deliveryKey.isBlank()) {
            throw new IllegalArgumentException("deliveryId is required");
        }
        if (proposals == null || proposals.isEmpty()) {
            return new TenantAdmissionResult(0, false);
        }

        em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                .setParameter("tenant", tenantId.toString()).getSingleResult();
        // [Reused: SourceRequestDatabase.constrain] Bounds statement, lock, and idle-in-tx timeouts
        SourceRequestDatabase.constrain(em);

        Map<UUID, UUID> repoToGithub = new HashMap<>();
        TreeSet<UUID> sortedGithubIds = new TreeSet<>();
        TreeSet<UUID> sortedRepoIds = new TreeSet<>();

        for (Proposal p : proposals) {
            UUID repoId = p.binding().repository();
            sortedRepoIds.add(repoId);
            UUID githubId = p.githubConnectionId();
            if (githubId == null) {
                var rows = em.createNativeQuery("""
                        SELECT github_connection_id FROM repository.repository_connections
                        WHERE tenant_id = :tenant AND repository_connection_id = :repo
                        """)
                        .setParameter("tenant", tenantId)
                        .setParameter("repo", repoId)
                        .getResultList();
                if (rows.isEmpty()) {
                    throw new IllegalStateException("Repository connection unavailable during admission");
                }
                githubId = (UUID) rows.getFirst();
            }
            repoToGithub.put(repoId, githubId);
            sortedGithubIds.add(githubId);
        }

        // Canonical lock order: github_connections -> repository_connections (ascending UUID)
        for (UUID githubId : sortedGithubIds) {
            var locked = em.createNativeQuery("""
                    SELECT github_connection_id FROM repository.github_connections
                    WHERE tenant_id = :tenant AND github_connection_id = :github FOR NO KEY UPDATE
                    """)
                    .setParameter("tenant", tenantId)
                    .setParameter("github", githubId)
                    .getResultList();
            if (locked.isEmpty()) {
                throw new IllegalStateException("GitHub connection unavailable during admission");
            }
        }
        for (UUID repoId : sortedRepoIds) {
            var locked = em.createNativeQuery("""
                    SELECT github_connection_id, status FROM repository.repository_connections
                    WHERE tenant_id = :tenant AND repository_connection_id = :repo FOR NO KEY UPDATE
                    """)
                    .setParameter("tenant", tenantId)
                    .setParameter("repo", repoId)
                    .getResultList();
            if (locked.isEmpty()) {
                throw new IllegalStateException("Repository connection unavailable during admission");
            }
            Object[] row = (Object[]) locked.getFirst();
            if (!Objects.equals(repoToGithub.get(repoId), row[0])) {
                throw new IllegalStateException("Binding changed during lock");
            }
            // A concurrent disconnect can invalidate one proposal without affecting its siblings.
            if (RepositoryConnectionStatus.DISCONNECTED.equals(row[1])) {
                repoToGithub.remove(repoId);
            }
        }
        if (repoToGithub.isEmpty()) {
            return new TenantAdmissionResult(0, false);
        }

        Map<UUID, UUID> deliveryIdsByGithub = new LinkedHashMap<>();
        boolean sawDuplicate = false;
        for (UUID githubId : new TreeSet<>(repoToGithub.values())) {
            var inserted = em.createNativeQuery("""
                    INSERT INTO repository.webhook_deliveries
                        (tenant_id, github_connection_id, provider_delivery_key, event_type, classification)
                    VALUES (:tenant, :github, :key, :event, 'ADMITTING')
                    ON CONFLICT (tenant_id, github_connection_id, provider_delivery_key) DO NOTHING
                    RETURNING delivery_id
                    """)
                    .setParameter("tenant", tenantId)
                    .setParameter("github", githubId)
                    .setParameter("key", deliveryKey)
                    .setParameter("event", eventType == null || eventType.isBlank() ? "unknown" : eventType)
                    .getResultList();
            if (inserted.isEmpty()) {
                sawDuplicate = true;
            } else {
                deliveryIdsByGithub.put(githubId, (UUID) inserted.getFirst());
            }
        }

        if (deliveryIdsByGithub.isEmpty()) {
            return new TenantAdmissionResult(0, true);
        }

        int acceptedCount = 0;
        Map<UUID, String> deliveryClassifications = new HashMap<>();

        List<Proposal> orderedProposals = proposals.stream()
                .sorted(Comparator.comparing(p -> p.binding().repository()))
                .toList();

        for (Proposal proposal : orderedProposals) {
            UUID repoId = proposal.binding().repository();
            UUID githubId = repoToGithub.get(repoId);
            UUID deliveryId = deliveryIdsByGithub.get(githubId);
            if (deliveryId == null) {
                continue;
            }

            verifyFencesInTransaction(tenantId, proposal);

            // [Reused: SourceObservationCore.writeVerifiedWebhook] Participates in caller tx to update head & bump generation
            var writeResult = observationCore.writeVerifiedWebhook(proposal);
            if (writeResult.getOutcome() != Outcome.ACCEPTED || writeResult.getHead() == null) {
                throw new IllegalStateException("Source observation rejected: " + writeResult.getOutcome());
            }
            long targetGeneration = writeResult.getHead().getTargetGeneration();

            if (proposal.deleted() || proposal.intent() == null) {
                String lifecycleKey = lifecycleKey(proposal, targetGeneration);
                String canonicalTargetKind = proposal.kind() == TargetKind.PR ? "PULL_REQUEST" : "TRACKED_BRANCH";
                var occRows = em.createNativeQuery("""
                        INSERT INTO repository.webhook_occurrences
                            (tenant_id, workspace_id, repository_connection_id, delivery_id,
                             target_kind, target_ref, target_generation, logical_occurrence_key, disposition)
                        VALUES (:tenant, :workspace, :repo, :delivery, :kind, :ref, :gen, :occKey, 'LIFECYCLE_INVALIDATED')
                        ON CONFLICT (tenant_id, repository_connection_id, logical_occurrence_key) DO NOTHING
                        RETURNING occurrence_id
                        """)
                        .setParameter("tenant", tenantId)
                        .setParameter("workspace", proposal.binding().workspace())
                        .setParameter("repo", repoId)
                        .setParameter("delivery", deliveryId)
                        .setParameter("kind", canonicalTargetKind)
                        .setParameter("ref", proposal.canonicalRef())
                        .setParameter("gen", targetGeneration)
                        .setParameter("occKey", lifecycleKey)
                        .getResultList();
                if (!occRows.isEmpty()) {
                    deliveryClassifications.putIfAbsent(deliveryId, "LIFECYCLE_ONLY");
                }
                continue;
            }

            C1OutboxEvent event = eventFactory.build(
                    outboxProperties.getTopic(),
                    deliveryKey,
                    correlationId,
                    proposal,
                    targetGeneration);

            var occRows = em.createNativeQuery("""
                    INSERT INTO repository.webhook_occurrences
                        (tenant_id, workspace_id, repository_connection_id, delivery_id,
                         target_kind, target_ref, target_generation, processing_mode, comparison_kind,
                         base_sha, head_sha, semantic_fingerprint, logical_occurrence_key, disposition)
                    VALUES (:tenant, :workspace, :repo, :delivery, :kind, :ref, :gen, :mode, :comp,
                            :baseSha, :headSha, :fp, :occKey, 'OUTBOX_ENQUEUED')
                    ON CONFLICT (tenant_id, repository_connection_id, logical_occurrence_key) DO NOTHING
                    RETURNING occurrence_id
                    """)
                    .setParameter("tenant", tenantId)
                    .setParameter("workspace", proposal.binding().workspace())
                    .setParameter("repo", repoId)
                    .setParameter("delivery", deliveryId)
                    .setParameter("kind", proposal.intent().targetKind())
                    .setParameter("ref", proposal.canonicalRef())
                    .setParameter("gen", targetGeneration)
                    .setParameter("mode", proposal.intent().processingMode())
                    .setParameter("comp", proposal.intent().comparisonKind())
                    .setParameter("baseSha", proposal.baseSha())
                    .setParameter("headSha", proposal.headSha())
                    .setParameter("fp", event.semanticFingerprint())
                    .setParameter("occKey", event.logicalOccurrenceKey())
                    .getResultList();

            if (occRows.isEmpty()) {
                sawDuplicate = true;
                deliveryClassifications.putIfAbsent(deliveryId, "DUPLICATE_OCCURRENCE");
                continue;
            }

            UUID occurrenceId = (UUID) occRows.getFirst();
            em.createNativeQuery("""
                    INSERT INTO repository.repository_event_outbox
                        (event_id, tenant_id, workspace_id, repository_connection_id, occurrence_id, delivery_id,
                         correlation_id, event_type, schema_version, topic, partition_key,
                         semantic_fingerprint, logical_occurrence_key, payload, max_attempts)
                    VALUES (:eventId, :tenant, :workspace, :repo, :occurrenceId, :deliveryId,
                            :correlationId, :eventType, :schemaVersion, :topic, :partitionKey,
                            :fp, :occKey, CAST(:payload AS jsonb), :maxAttempts)
                    """)
                    .setParameter("eventId", event.eventId())
                    .setParameter("tenant", tenantId)
                    .setParameter("workspace", proposal.binding().workspace())
                    .setParameter("repo", repoId)
                    .setParameter("occurrenceId", occurrenceId)
                    .setParameter("deliveryId", deliveryId)
                    .setParameter("correlationId", event.correlationId())
                    .setParameter("eventType", event.eventType())
                    .setParameter("schemaVersion", event.schemaVersion())
                    .setParameter("topic", event.topic())
                    .setParameter("partitionKey", event.partitionKey())
                    .setParameter("fp", event.semanticFingerprint())
                    .setParameter("occKey", event.logicalOccurrenceKey())
                    .setParameter("payload", event.payloadJson())
                    .setParameter("maxAttempts", outboxProperties.getMaxAttempts())
                    .executeUpdate();

            acceptedCount++;
            deliveryClassifications.put(deliveryId, "OUTBOX_ENQUEUED");
        }

        for (UUID deliveryId : deliveryIdsByGithub.values()) {
            String classification = deliveryClassifications.getOrDefault(deliveryId, "IGNORED");
            em.createNativeQuery("""
                    UPDATE repository.webhook_deliveries
                    SET classification = :classification
                    WHERE tenant_id = :tenant AND delivery_id = :delivery
                    """)
                    .setParameter("classification", classification)
                    .setParameter("tenant", tenantId)
                    .setParameter("delivery", deliveryId)
                    .executeUpdate();
        }

        return new TenantAdmissionResult(acceptedCount, sawDuplicate);
    }

    private void verifyFencesInTransaction(UUID tenantId, Proposal proposal) {
        var rows = em.createNativeQuery("""
                SELECT r.workspace_id,
                       concat('v1:', r.config_revision, ':', g.config_revision),
                       case when r.binding_parent_revision = g.config_revision then r.binding_revision else 0 end
                FROM repository.repository_connections r
                JOIN repository.github_connections g
                  ON g.tenant_id = r.tenant_id AND g.github_connection_id = r.github_connection_id
                WHERE r.tenant_id = :tenant AND r.repository_connection_id = :repo
                  AND r.status = 'ACTIVE' AND g.status IN ('CONNECTED', 'ACTIVE')
                """)
                .setParameter("tenant", tenantId)
                .setParameter("repo", proposal.binding().repository())
                .getResultList();
        if (rows.isEmpty()) {
            throw new IllegalStateException("Active binding unavailable");
        }
        Object[] row = (Object[]) rows.getFirst();
        UUID currentWorkspace = (UUID) row[0];
        String currentConfig = (String) row[1];
        long currentBindingRev = ((Number) row[2]).longValue();

        if (!proposal.binding().workspace().equals(currentWorkspace)
                || currentBindingRev <= 0
                || currentBindingRev != proposal.bindingRevision()
                || !proposal.configRevision().equals(currentConfig)) {
            throw new IllegalStateException("Binding or configuration revision changed before admission");
        }

        var policy = policyStore.readInTransaction(tenantId, currentWorkspace, proposal.binding().repository());
        if (policy.revision() != proposal.policyRevision()) {
            throw new IllegalStateException("Effective trigger policy revision changed before admission");
        }
        if (proposal.kind() == TargetKind.BRANCH && !proposal.deleted()
                && !(policy.commitAutomation() && policy.mergeAutomation())) {
            throw new IllegalStateException("Push automation disabled by current policy");
        }
    }

    private String lifecycleKey(Proposal proposal, long targetGeneration) {
        try {
            var values = List.of(
                    "LIFECYCLE",
                    proposal.binding().tenant().toString(),
                    proposal.binding().workspace().toString(),
                    proposal.binding().repository().toString(),
                    proposal.kind().name(),
                    proposal.canonicalRef(),
                    targetGeneration);
            byte[] bytes = json.writeValueAsString(values).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
