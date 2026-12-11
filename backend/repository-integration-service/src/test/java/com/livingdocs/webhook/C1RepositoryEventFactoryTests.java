package com.livingdocs.webhook;

import static org.junit.jupiter.api.Assertions.*;

import com.livingdocs.model.TargetKind;
import com.livingdocs.repository.WebhookBindingDirectory;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class C1RepositoryEventFactoryTests {
    private static final String SHA_A = "a".repeat(40);
    private static final String SHA_B = "b".repeat(40);
    private static final String ZERO_SHA = "0".repeat(40);
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-11T12:00:00Z"), ZoneOffset.UTC);

    private final JsonMapper json = new JsonMapper();
    private final C1RepositoryEventFactory factory = new C1RepositoryEventFactory(json, FIXED_CLOCK);

    @Test
    void buildsValidC1EventForTrackedBranchPushAndMatchesC1IdentityVectors() throws Exception {
        UUID tenant = UUID.fromString("22222222-2222-4222-8222-222222222222");
        UUID workspace = UUID.fromString("33333333-3333-4333-8333-333333333333");
        UUID repository = UUID.fromString("44444444-4444-4444-8444-444444444444");
        UUID githubConnectionId = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();
        String deliveryId = UUID.randomUUID().toString();

        var proposal = new WebhookFoundation.Proposal(
                new WebhookBindingDirectory.Binding(tenant, workspace, repository),
                TargetKind.BRANCH,
                "refs/heads/main",
                new WebhookClassifier.Intent("OFFICIAL_PROCESSING", "TRACKED_BRANCH", "PUSH_BEFORE_AFTER"),
                SHA_A,
                SHA_B,
                null,
                "51",
                true,
                false,
                "v1:1:2",
                9L,
                7L,
                0L,
                Instant.now().plusSeconds(5),
                githubConnectionId,
                new RepositoryIdentity("51", "livingdocs-org", "livingdocs-core"),
                null);

        C1OutboxEvent event = factory.build("livingdocs.repository.events.v1", deliveryId, correlationId, proposal, 3L);

        assertEquals("RepositorySourceChanged", event.eventType());
        assertEquals(1, event.schemaVersion());
        assertEquals("livingdocs.repository.events.v1", event.topic());
        assertEquals(C1Identity.partition(tenant, workspace, repository, "TRACKED_BRANCH", "refs/heads/main"),
                event.partitionKey());
        assertEquals(C1Identity.fingerprint(tenant, workspace, repository, "OFFICIAL_PROCESSING", "TRACKED_BRANCH",
                "refs/heads/main", "PUSH_BEFORE_AFTER", SHA_A, SHA_B), event.semanticFingerprint());
        assertEquals(C1Identity.occurrence(tenant, workspace, repository, "OFFICIAL_PROCESSING", "TRACKED_BRANCH",
                "refs/heads/main", "PUSH_BEFORE_AFTER", SHA_A, SHA_B, 3L), event.logicalOccurrenceKey());

        JsonNode root = json.readTree(event.payloadJson());
        assertEquals(Set.of("eventId", "eventType", "schemaVersion", "occurredAt", "correlationId", "origin", "scope", "source"),
                fieldNames(root));
        assertEquals(event.eventId().toString(), root.get("eventId").asString());
        assertEquals("RepositorySourceChanged", root.get("eventType").asString());
        assertEquals(1, root.get("schemaVersion").asInt());
        assertEquals("2026-12-11T12:00:00Z", root.get("occurredAt").asString());
        assertEquals(correlationId.toString(), root.get("correlationId").asString());

        JsonNode origin = root.get("origin");
        assertEquals(Set.of("producer", "provider", "deliveryId"), fieldNames(origin));
        assertEquals("S02", origin.get("producer").asString());
        assertEquals("GITHUB", origin.get("provider").asString());
        assertEquals(deliveryId, origin.get("deliveryId").asString());

        JsonNode scope = root.get("scope");
        assertEquals(Set.of("tenantId", "workspaceId", "repositoryConnectionId", "repository", "bindingRevision", "policyRevision"),
                fieldNames(scope));
        assertEquals("livingdocs-org", scope.get("repository").get("owner").asString());
        assertEquals("livingdocs-core", scope.get("repository").get("name").asString());
        assertEquals(9L, scope.get("bindingRevision").asLong());
        assertEquals(7L, scope.get("policyRevision").asLong());

        JsonNode source = root.get("source");
        assertEquals(Set.of("processingMode", "targetKind", "targetRef", "targetGeneration", "isForcePush", "comparison"),
                fieldNames(source));
        assertFalse(source.has("pullRequest"));
        assertTrue(source.get("isForcePush").asBoolean());
        assertEquals(3L, source.get("targetGeneration").asLong());
        assertEquals(Set.of("kind", "baseSha", "headSha"), fieldNames(source.get("comparison")));
    }

    @Test
    void buildsValidC1EventForForkPullRequestAndBranchCreation() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID repository = UUID.randomUUID();
        UUID githubConnectionId = UUID.randomUUID();

        var prProposal = new WebhookFoundation.Proposal(
                new WebhookBindingDirectory.Binding(tenant, workspace, repository),
                TargetKind.PR,
                "42",
                new WebhookClassifier.Intent("PR_VERIFICATION", "PULL_REQUEST", "PR_BASE_HEAD"),
                SHA_A,
                SHA_B,
                "refs/heads/main",
                "61",
                false,
                false,
                "v1:1:2",
                5L,
                4L,
                1L,
                Instant.now().plusSeconds(5),
                githubConnectionId,
                new RepositoryIdentity("51", "livingdocs-org", "livingdocs-core"),
                new RepositoryIdentity("61", "fork-user", "livingdocs-core"));

        C1OutboxEvent prEvent = factory.build("livingdocs.repository.events.v1", UUID.randomUUID().toString(),
                UUID.randomUUID(), prProposal, 2L);
        JsonNode prRoot = json.readTree(prEvent.payloadJson());
        JsonNode prSource = prRoot.get("source");
        assertEquals("PR_VERIFICATION", prSource.get("processingMode").asString());
        assertEquals("PULL_REQUEST", prSource.get("targetKind").asString());
        assertEquals("refs/pull/42/head", prSource.get("targetRef").asString());
        assertFalse(prSource.has("isForcePush"));
        assertTrue(prSource.has("pullRequest"));
        assertEquals(42, prSource.get("pullRequest").get("number").asInt());
        assertEquals("refs/heads/main", prSource.get("pullRequest").get("baseRef").asString());
        assertEquals("fork-user", prSource.get("pullRequest").get("headRepository").get("owner").asString());

        var initProposal = new WebhookFoundation.Proposal(
                new WebhookBindingDirectory.Binding(tenant, workspace, repository),
                TargetKind.BRANCH,
                "refs/heads/release/v1",
                new WebhookClassifier.Intent("OFFICIAL_PROCESSING", "TRACKED_BRANCH", "INITIAL_ASSESSMENT"),
                null,
                SHA_B,
                null,
                "51",
                false,
                false,
                "v1:1:2",
                5L,
                4L,
                0L,
                Instant.now().plusSeconds(5),
                githubConnectionId,
                new RepositoryIdentity("51", "livingdocs-org", "livingdocs-core"),
                null);

        C1OutboxEvent initEvent = factory.build("livingdocs.repository.events.v1", UUID.randomUUID().toString(),
                UUID.randomUUID(), initProposal, 1L);
        JsonNode initSource = json.readTree(initEvent.payloadJson()).get("source");
        assertFalse(initSource.has("isForcePush"));
        assertFalse(initSource.has("pullRequest"));
        assertFalse(initSource.get("comparison").has("baseSha"));
        assertEquals("INITIAL_ASSESSMENT", initSource.get("comparison").get("kind").asString());
    }

    @Test
    void rejectsMissingRepositoryIdentityOrZeroShaOrInvalidGeneration() {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID repository = UUID.randomUUID();

        var missingRepo = new WebhookFoundation.Proposal(
                new WebhookBindingDirectory.Binding(tenant, workspace, repository),
                TargetKind.BRANCH,
                "refs/heads/main",
                new WebhookClassifier.Intent("OFFICIAL_PROCESSING", "TRACKED_BRANCH", "PUSH_BEFORE_AFTER"),
                SHA_A,
                SHA_B,
                null,
                "51",
                false,
                false,
                "v1:1:2",
                1L,
                1L,
                0L,
                Instant.now().plusSeconds(5));

        assertThrows(IllegalArgumentException.class, () -> factory.build(
                "livingdocs.repository.events.v1", UUID.randomUUID().toString(), UUID.randomUUID(), missingRepo, 1L));

        var zeroHead = new WebhookFoundation.Proposal(
                new WebhookBindingDirectory.Binding(tenant, workspace, repository),
                TargetKind.BRANCH,
                "refs/heads/main",
                new WebhookClassifier.Intent("OFFICIAL_PROCESSING", "TRACKED_BRANCH", "PUSH_BEFORE_AFTER"),
                SHA_A,
                ZERO_SHA,
                null,
                "51",
                false,
                false,
                "v1:1:2",
                1L,
                1L,
                0L,
                Instant.now().plusSeconds(5),
                UUID.randomUUID(),
                new RepositoryIdentity("51", "livingdocs-org", "livingdocs-core"),
                null);

        assertThrows(IllegalArgumentException.class, () -> factory.build(
                "livingdocs.repository.events.v1", UUID.randomUUID().toString(), UUID.randomUUID(), zeroHead, 1L));
        assertThrows(IllegalArgumentException.class, () -> factory.build(
                "livingdocs.repository.events.v1", UUID.randomUUID().toString(), UUID.randomUUID(), zeroHead, 0L));
    }

    private static Set<String> fieldNames(JsonNode node) {
        return Set.copyOf(node.propertyNames());
    }
}
