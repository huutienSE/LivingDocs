package com.livingdocs.document.client;

import com.livingdocs.document.exception.*;
import com.livingdocs.document.mapper.SourceValidationMapper;
import com.livingdocs.document.model.*;
import com.sun.net.httpserver.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mapstruct.factory.Mappers;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static org.assertj.core.api.Assertions.*;

/** Controlled transport tests, not evidence of a live S01/S02/GitHub integration. */
class S02SourceReviewValidatorTest {
    @TempDir Path directory;
    final JsonMapper json = JsonMapper.builder().findAndAddModules()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
    final SourceValidationMapper mapper = Mappers.getMapper(SourceValidationMapper.class);
    final DocumentVersion version = new DocumentVersion(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), UUID.randomUUID(), "a".repeat(40), DocumentState.IN_REVIEW, ReviewStage.STAFF_REVIEW,
            4, "TRACKED_BRANCH", "refs/heads/main", "config-7");
    HttpServer server;
    ExecutorService executor;
    Path secret;
    String base, tokenAuthorization, sourceAuthorization, correlation;
    JsonNode issuance, validation;
    int tokenCalls, validationCalls, tokenStatus = 200, status = 200;
    String error = "SOURCE_UNAVAILABLE", type = "application/json";
    String successCode = "SOURCE_VALIDATED";
    Consumer<ObjectNode> mutate = ignored -> {};
    boolean oversized, malformed, stall;

    @BeforeEach void start() throws Exception {
        secret = directory.resolve("s04.secret");
        Files.writeString(secret, "transport-test-only\n");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(executor);
        server.createContext("/internal/v1/auth/service-tokens", exchange -> {
            tokenCalls++;
            tokenAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
            issuance = json.readTree(exchange.getRequestBody().readAllBytes());
            send(exchange, tokenStatus, "application/json", json.writeValueAsBytes(Map.of("code", "SERVICE_TOKEN_ISSUED",
                    "data", Map.of("accessToken", "source-service-token", "tokenType", "Bearer", "expiresIn", 60))));
        });
        server.createContext("/internal/v1/source/validate", exchange -> {
            validationCalls++;
            sourceAuthorization = exchange.getRequestHeaders().getFirst("Authorization");
            correlation = exchange.getRequestHeaders().getFirst("X-Correlation-ID");
            validation = json.readTree(exchange.getRequestBody().readAllBytes());
            Instant now = Instant.now();
            var receipt = json.createObjectNode().put("validationStatus", "PASS").put("reason", "CURRENT")
                    .put("validationId", UUID.randomUUID().toString()).put("tenantId", version.tenantId().toString())
                    .put("workspaceId", version.workspaceId().toString())
                    .put("repositoryConnectionId", version.repositoryConnectionId().toString())
                    .put("targetKind", version.sourceTargetKind()).put("targetRef", version.sourceTargetRef())
                    .put("validatedHeadSha", version.sourceSha()).put("configRevision", version.sourceConfigRevision())
                    .put("sourceRevision", "17").put("checkedAt", now.toString()).put("expiresAt", now.plusSeconds(30).toString());
            mutate.accept(receipt);
            byte[] body = status == 200 ? json.writeValueAsBytes(Map.of("code", successCode, "data", receipt))
                    : json.writeValueAsBytes(Map.of("code", error));
            if (oversized) body = new byte[262145];
            if (malformed) body = "invalid json with private provider detail".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            if (stall) {
                exchange.getResponseHeaders().set("Content-Type", type);
                exchange.sendResponseHeaders(status, body.length);
                try (var out = exchange.getResponseBody()) {
                    out.write(body, 0, 1); out.flush();
                    try { Thread.sleep(2500); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                } finally { exchange.close(); }
            } else send(exchange, status, type, body);
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach void stop() { server.stop(0); executor.shutdownNow(); }

    void send(HttpExchange exchange, int code, String media, byte[] bytes) throws java.io.IOException {
        exchange.getResponseHeaders().set("Content-Type", media);
        exchange.sendResponseHeaders(code, bytes.length);
        try (var out = exchange.getResponseBody()) { out.write(bytes); }
        finally { exchange.close(); }
    }

    S02SourceReviewValidator client() {
        return new S02SourceReviewValidator(json, mapper, base + "/internal/v1/auth/service-tokens",
                base + "/internal/v1/source/validate", secret.toString(), 1, true);
    }

    void unavailable() {
        assertThatThrownBy(() -> client().validate(version, "test-source-correlation"))
                .isInstanceOf(SourceValidationUnavailableException.class)
                .hasMessageNotContaining("transport-test-only")
                .hasMessageNotContaining("private provider").hasMessageNotContaining("source-service-token");
    }

    @Test void bindsTokenAndBodyToCanonicalScopeAndNeverCachesEvidence() {
        var result = client().validate(version, "source-request-1");
        result.requireMatches(version, Instant.now());
        assertThat(result.targetRef()).isEqualTo("refs/heads/main");
        assertThat(result.configRevision()).isEqualTo("config-7");
        assertThat(result.sourceRevision()).isEqualTo("17");
        assertThat(issuance.path("audience").asString()).isEqualTo("livingdocs-s02-internal");
        assertThat(issuance.path("operation").asString()).isEqualTo("source:validate");
        assertThat(issuance.path("path").asString()).isEqualTo("/internal/v1/source/validate");
        assertThat(issuance.path("method").asString()).isEqualTo("POST");
        assertThat(issuance.path("tenantId").asString()).isEqualTo(version.tenantId().toString());
        assertThat(issuance.path("workspaceId").asString()).isEqualTo(version.workspaceId().toString());
        assertThat(issuance.path("repositoryConnectionId").asString()).isEqualTo(version.repositoryConnectionId().toString());
        assertThat(issuance.has("actorTokenSha256")).isFalse();
        assertThat(issuance.has("action")).isFalse();
        assertThat(tokenAuthorization).startsWith("Basic ");
        assertThat(sourceAuthorization).isEqualTo("Bearer source-service-token");
        assertThat(correlation).isEqualTo("source-request-1");
        assertThat(validation.path("targetRef").asString()).isEqualTo(version.sourceTargetRef());
        assertThat(validation.path("boundHeadSha").asString()).isEqualTo(version.sourceSha());
        assertThat(validation.path("configRevision").asString()).isEqualTo(version.sourceConfigRevision());
        client().validate(version);
        assertThat(tokenCalls).isEqualTo(2);
        assertThat(validationCalls).isEqualTo(2);
    }

    @Test void acceptsOnlyExplicitBooleanCandidateAuthorityProof() {
        var event = json.createObjectNode().put("targetGeneration", 17);
        mutate = node -> node.put("eventAuthorityVerified", true);
        var result = client().validateCandidate(version, "candidate-source-request", event);
        result.requireMatches(version, Instant.now());
        assertThat(issuance.path("operation").asString()).isEqualTo("source:candidate-validate");
        assertThat(validation.path("eventAuthority")).isEqualTo(event);

        for (Consumer<ObjectNode> alteration : List.<Consumer<ObjectNode>>of(
                node -> node.remove("eventAuthorityVerified"),
                node -> node.put("eventAuthorityVerified", false),
                node -> node.put("eventAuthorityVerified", "true"))) {
            mutate = alteration;
            assertThatThrownBy(() -> client().validateCandidate(version, "candidate-source-request", event))
                    .isInstanceOf(SourceValidationUnavailableException.class);
        }
    }

    @Test void rejectsWrongScopeBindingShaAndInvalidEvidence() {
        for (String field : List.of("tenantId", "workspaceId", "repositoryConnectionId", "validationId")) {
            mutate = node -> node.put(field, "invalid-uuid"); unavailable();
        }
        for (String field : List.of("tenantId", "workspaceId", "repositoryConnectionId")) {
            mutate = node -> node.put(field, UUID.randomUUID().toString()); unavailable();
        }
        for (String field : List.of("targetKind", "targetRef", "configRevision", "validatedHeadSha", "sourceRevision", "validationStatus", "reason")) {
            mutate = node -> node.put(field, "wrong"); unavailable();
        }
        for (String field : List.of("validationId", "checkedAt", "expiresAt", "configRevision")) {
            mutate = node -> node.remove(field); unavailable();
        }
        mutate = node -> node.put("checkedAt", Instant.now().minusSeconds(40).toString()); unavailable();
        mutate = node -> node.put("checkedAt", Instant.now().plusSeconds(10).toString()); unavailable();
        mutate = node -> node.put("expiresAt", Instant.now().minusSeconds(1).toString()); unavailable();
        mutate = node -> node.put("expiresAt", Instant.now().plusSeconds(120).toString()); unavailable();
        mutate = node -> node.put("sourceRevision", 17); unavailable();
        mutate = node -> node.put("validationId", "1-1-1-1-1"); unavailable();
    }

    @Test void mapsOnlyExplicitBindingChangesToConflict() {
        type = "application/problem+json";
        for (String code : List.of("STALE_SHA", "CONFIG_CHANGED", "CONNECTION_INACTIVE", "UNKNOWN_REF", "UNKNOWN_CONNECTION")) {
            error = code; status = code.startsWith("UNKNOWN") ? 404 : 409;
            assertThatThrownBy(() -> client().validate(version)).isInstanceOf(SourceChangedException.class);
        }
        for (int code : List.of(401, 403, 409, 429, 500, 503, 302)) {
            status = code; error = "SOURCE_UNAVAILABLE"; unavailable();
        }
    }

    @Test void rejectsWrongEnvelopeMediaMalformedAndOversizedBody() {
        successCode = "SOURCE_RESOLVED"; unavailable(); successCode = "SOURCE_VALIDATED";
        type = "text/plain"; unavailable(); type = "application/json";
        malformed = true; unavailable(); malformed = false;
        oversized = true; unavailable();
    }

    @Test void missingCanonicalProvenanceAndCredentialsNeverCallAuthority() throws Exception {
        var legacy = new DocumentVersion(version.id(), version.tenantId(), version.documentId(), version.workspaceId(),
                version.repositoryConnectionId(), version.sourceSha(), version.state(), version.reviewStage(), version.revision());
        assertThatThrownBy(() -> client().validate(legacy)).isInstanceOf(SourceValidationUnavailableException.class);
        Files.writeString(secret, "\n"); unavailable();
        assertThat(tokenCalls).isZero(); assertThat(validationCalls).isZero();
    }

    @Test void tokenRejectionStopsBeforeS02() {
        tokenStatus = 403; unavailable(); assertThat(validationCalls).isZero();
    }

    @Test void rejectsInsecureOrNonCanonicalProductionEndpoints() {
        assertThatThrownBy(() -> new S02SourceReviewValidator(json, mapper, base + "/internal/v1/auth/service-tokens",
                base + "/internal/v1/source/validate", secret.toString(), 17)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new S02SourceReviewValidator(json, mapper, "https://s01/internal/v1/auth/service-tokens",
                "https://s02/wrong", secret.toString(), 17)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void stalledResponseBodyIsBoundedAndDoesNotRetry() {
        stall = true;
        long started = System.nanoTime(); unavailable();
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - started)).isLessThan(java.time.Duration.ofSeconds(3));
        assertThat(validationCalls).isEqualTo(1);
    }
}
