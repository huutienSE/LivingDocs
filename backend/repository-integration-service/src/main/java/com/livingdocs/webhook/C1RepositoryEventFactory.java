package com.livingdocs.webhook;

import com.livingdocs.model.TargetKind;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Constructs and self-validates immutable C1 RepositorySourceChanged v1 events
 * using verified S02 scope, authoritative targetGeneration, and C1Identity vectors.
 */
@Component
public class C1RepositoryEventFactory {
    private static final String EVENT_TYPE = "RepositorySourceChanged";
    private static final int SCHEMA_VERSION = 1;
    private static final String ZERO_SHA = "0".repeat(40);

    private final JsonMapper json;
    private final Clock clock;

    @Autowired
    public C1RepositoryEventFactory(JsonMapper json) {
        this(json, Clock.systemUTC());
    }

    public C1RepositoryEventFactory(JsonMapper json, Clock clock) {
        this.json = Objects.requireNonNull(json, "json required");
        this.clock = Objects.requireNonNull(clock, "clock required");
    }

    public C1OutboxEvent build(
            String topic,
            String deliveryId,
            UUID correlationId,
            WebhookFoundation.Proposal proposal,
            long targetGeneration) {
        Objects.requireNonNull(proposal, "proposal required");
        Objects.requireNonNull(correlationId, "correlationId required");
        if (proposal.deleted() || proposal.intent() == null) {
            throw new IllegalArgumentException("Lifecycle-only proposal cannot produce a C1 source-change event");
        }
        if (targetGeneration <= 0) {
            throw new IllegalArgumentException("Authoritative targetGeneration must be positive");
        }
        if (proposal.bindingRevision() < 1 || proposal.policyRevision() < 1) {
            throw new IllegalArgumentException("bindingRevision and policyRevision must be >= 1");
        }
        if (proposal.repository() == null) {
            throw new IllegalArgumentException("Verified repository identity is required for C1 event");
        }
        if (deliveryId == null || deliveryId.isBlank() || deliveryId.length() > 128) {
            throw new IllegalArgumentException("Valid deliveryId is required");
        }

        var binding = proposal.binding();
        var intent = proposal.intent();
        String canonicalRef = proposal.canonicalRef();
        String headSha = requireSha(proposal.headSha(), "headSha");

        String comparisonKind = intent.comparisonKind();
        String baseSha = null;
        if ("PR_BASE_HEAD".equals(comparisonKind) || "PUSH_BEFORE_AFTER".equals(comparisonKind)) {
            baseSha = requireSha(proposal.baseSha(), "baseSha");
        } else if (!"INITIAL_ASSESSMENT".equals(comparisonKind)) {
            throw new IllegalArgumentException("Unsupported C1 comparison kind: " + comparisonKind);
        }

        if ("PR_VERIFICATION".equals(intent.processingMode())) {
            if (proposal.kind() != TargetKind.PR
                    || !"PULL_REQUEST".equals(intent.targetKind())
                    || !"PR_BASE_HEAD".equals(comparisonKind)
                    || !canonicalRef.matches("^refs/pull/[1-9][0-9]*/head$")
                    || proposal.headRepository() == null
                    || proposal.baseRef() == null
                    || !TargetKind.BRANCH.isValidRef(proposal.baseRef())) {
                throw new IllegalArgumentException("Invalid PR_VERIFICATION C1 proposal");
            }
        } else if ("OFFICIAL_PROCESSING".equals(intent.processingMode())) {
            if (proposal.kind() != TargetKind.BRANCH
                    || !"TRACKED_BRANCH".equals(intent.targetKind())
                    || "PR_BASE_HEAD".equals(comparisonKind)
                    || !TargetKind.BRANCH.isValidRef(canonicalRef)) {
                throw new IllegalArgumentException("Invalid OFFICIAL_PROCESSING C1 proposal");
            }
        } else {
            throw new IllegalArgumentException("Unsupported C1 processingMode: " + intent.processingMode());
        }

        UUID eventId = UUID.randomUUID();
        String occurredAt = DateTimeFormatter.ISO_INSTANT.format(Instant.now(clock));

        // [Reused: C1Identity] Canonical partition key, semantic fingerprint, and occurrence key
        String partitionKey = C1Identity.partition(
                binding.tenant(), binding.workspace(), binding.repository(), intent.targetKind(), canonicalRef);
        String semanticFingerprint = C1Identity.fingerprint(
                binding.tenant(), binding.workspace(), binding.repository(),
                intent.processingMode(), intent.targetKind(), canonicalRef, comparisonKind, baseSha, headSha);
        String logicalOccurrenceKey = C1Identity.occurrence(
                binding.tenant(), binding.workspace(), binding.repository(),
                intent.processingMode(), intent.targetKind(), canonicalRef, comparisonKind, baseSha, headSha,
                targetGeneration);

        Map<String, Object> origin = new LinkedHashMap<>();
        origin.put("producer", "S02");
        origin.put("provider", "GITHUB");
        origin.put("deliveryId", deliveryId);

        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("tenantId", binding.tenant().toString());
        scope.put("workspaceId", binding.workspace().toString());
        scope.put("repositoryConnectionId", binding.repository().toString());
        scope.put("repository", repositoryMap(proposal.repository()));
        scope.put("bindingRevision", proposal.bindingRevision());
        scope.put("policyRevision", proposal.policyRevision());

        Map<String, Object> comparison = new LinkedHashMap<>();
        comparison.put("kind", comparisonKind);
        if (baseSha != null) {
            comparison.put("baseSha", baseSha);
        }
        comparison.put("headSha", headSha);

        Map<String, Object> source = new LinkedHashMap<>();
        source.put("processingMode", intent.processingMode());
        source.put("targetKind", intent.targetKind());
        source.put("targetRef", canonicalRef);
        source.put("targetGeneration", targetGeneration);
        if ("PR_VERIFICATION".equals(intent.processingMode())) {
            Map<String, Object> pr = new LinkedHashMap<>();
            pr.put("number", Integer.parseInt(proposal.ref()));
            pr.put("baseRef", proposal.baseRef());
            pr.put("headRepository", repositoryMap(proposal.headRepository()));
            source.put("pullRequest", pr);
        } else if ("PUSH_BEFORE_AFTER".equals(comparisonKind)) {
            source.put("isForcePush", proposal.forcePush());
        }
        source.put("comparison", comparison);

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", eventId.toString());
        envelope.put("eventType", EVENT_TYPE);
        envelope.put("schemaVersion", SCHEMA_VERSION);
        envelope.put("occurredAt", occurredAt);
        envelope.put("correlationId", correlationId.toString());
        envelope.put("origin", origin);
        envelope.put("scope", scope);
        envelope.put("source", source);

        String payloadJson = json.writeValueAsString(envelope);
        return new C1OutboxEvent(
                eventId,
                correlationId,
                deliveryId,
                EVENT_TYPE,
                SCHEMA_VERSION,
                topic,
                partitionKey,
                semanticFingerprint,
                logicalOccurrenceKey,
                payloadJson);
    }

    private static Map<String, Object> repositoryMap(RepositoryIdentity repo) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("providerRepositoryId", repo.providerRepositoryId());
        map.put("owner", repo.owner());
        map.put("name", repo.name());
        return map;
    }

    private static String requireSha(String sha, String field) {
        if (sha == null || !sha.matches("^[0-9a-f]{40}$") || ZERO_SHA.equals(sha)) {
            throw new IllegalArgumentException("Invalid non-zero lowercase SHA for " + field);
        }
        return sha;
    }
}
