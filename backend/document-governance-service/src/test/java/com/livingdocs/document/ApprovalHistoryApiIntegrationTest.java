package com.livingdocs.document;

import com.livingdocs.document.controller.VersionEtags;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static com.livingdocs.document.ManagerDecisionApiIntegrationTest.*;
import static com.livingdocs.document.ReviewApiIntegrationTest.execute;
import static com.livingdocs.document.ReviewApiIntegrationTest.scalar;
import static org.assertj.core.api.Assertions.*;

/** PostgreSQL/RLS is real; S01/S02/JWT are test-only authorities. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "springdoc.api-docs.enabled=true",
                "spring.datasource.hikari.maximum-pool-size=1",
                "spring.config.import="
        })
@Import(ReviewSourceValidationTestConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ApprovalHistoryApiIntegrationTest extends PostgresTestSupport {
    @LocalServerPort
    int port;

    private final JsonMapper json = new JsonMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    static HttpResponse<String> getAt(int port, UUID versionId, String token) throws Exception {
        return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + versionId + "/approval-history"))
                        .header("Authorization", "Bearer " + token)
                        .header("Accept", "application/json")
                        .header("X-Correlation-ID", "liv180-hist")
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static Fixture readable() throws Exception {
        var f = fixture();
        grantRead(f.author(), f.tenant(), f.workspace(), List.of("DEVELOPER"),
                List.of("DOCUMENT_READ", "WORKSPACE_VIEW"), List.of(f.repository()));
        return f;
    }

    private static void grantRead(UUID actor, UUID tenant, UUID workspace, List<String> roles,
                                  List<String> permissions, List<UUID> repos) {
        ReviewAuthorityTestServer.CONTEXTS.put(actor, ReviewAuthorityTestServer.context(actor, tenant,
                List.of(ReviewAuthorityTestServer.grant(workspace, roles, permissions, repos))));
    }

    private String path(UUID versionId) {
        return "/api/v1/document-versions/" + versionId + "/approval-history";
    }

    private HttpResponse<String> send(String pathAndQuery, String token, Map<String, String> headers) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + pathAndQuery))
                .header("X-Correlation-ID", "liv180-hist");
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        headers.forEach(builder::header);
        return http.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode data(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.headers().firstValue("X-Correlation-ID")).contains("liv180-hist");
        assertThat(response.headers().firstValue("ETag")).isEmpty();
        var body = json.readTree(response.body());
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("code", "message", "data");
        assertThat(body.path("code").asString()).isEqualTo("APPROVAL_HISTORY_LOADED");
        assertThat(body.path("message").asString()).isEqualTo("Approval history loaded");
        return body.path("data");
    }

    private void problem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
        var body = json.readTree(response.body());
        assertThat(body.path("status").asInt()).isEqualTo(status);
        assertThat(body.path("code").asString()).isEqualTo(code);
        assertThat(body.path("correlationId").asString()).isEqualTo("liv180-hist");
        if (status == 403) {
            assertThat(body.path("detail").asString().toLowerCase(Locale.ROOT)).doesNotContain("staff");
        }
        if (status == 401) {
            assertThat(response.headers().firstValue("WWW-Authenticate")).contains("Bearer");
        }
    }

    private String dbSnapshot(UUID versionId) throws Exception {
        return scalar("""
                SELECT v.state || '|' || coalesce(v.review_stage,'') || '|' || v.revision
                  || '|' || (SELECT count(*) FROM document.approval_decisions a WHERE a.document_version_id = v.document_version_id)
                  || '|' || (SELECT count(*) FROM document.review_decisions r WHERE r.document_version_id = v.document_version_id)
                  || '|' || (SELECT count(*) FROM document.document_audits d WHERE d.document_version_id = v.document_version_id)
                FROM document.document_versions v WHERE v.document_version_id = ?
                """, versionId).toString();
    }

    @Test
    void emptyHistory_returns200WithEmptyItemsAndCurrentVersionStatus() throws Exception {
        var f = readable();
        var body = data(send(path(f.version()), token(f.author()), Map.of()));

        assertThat(body.path("documentId").asString()).isEqualTo(f.document().toString());
        assertThat(body.path("versionId").asString()).isEqualTo(f.version().toString());
        assertThat(body.path("currentState").asString()).isEqualTo("IN_REVIEW");
        assertThat(body.path("currentReviewStage").asString()).isEqualTo("MANAGER_APPROVAL");
        assertThat(body.path("currentRevision").asLong()).isZero();
        assertThat(body.path("items").isArray()).isTrue();
        assertThat(body.path("items")).isEmpty();
        assertThat(body.path("page").asInt()).isZero();
        assertThat(body.path("size").asInt()).isEqualTo(20);
        assertThat(body.path("totalElements").asLong()).isZero();
        assertThat(body.path("totalPages").asInt()).isZero();
    }

    @Test
    void tracesMultiRoundManagerDecisionsInAscendingRoundOrderWithoutMutatingDb() throws Exception {
        var f = readable();
        // Round 1: Manager returns to Staff via API-124
        var r1 = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + f.version() + "/manager-decisions"))
                .header("Authorization", "Bearer " + token(f.manager()))
                .header("Content-Type", "application/json")
                .header("If-Match", VersionEtags.format(f.version(), 0))
                .header("Idempotency-Key", "hist-round-1")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of(
                        "decision", "RETURN_TO_STAFF",
                        "reason", "Verify section 3 evidence",
                        "evidenceRefs", List.of(f.evidence())))))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r1.statusCode()).as(r1.body()).isEqualTo(200);

        // Staff PASS via API-120
        var sp = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + f.version() + "/staff-decisions"))
                .header("Authorization", "Bearer " + token(f.staff()))
                .header("Content-Type", "application/json")
                .header("If-Match", VersionEtags.format(f.version(), 1))
                .header("Idempotency-Key", "hist-staff-pass")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of(
                        "decision", "PASS",
                        "evidenceRefs", List.of(f.evidence())))))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(sp.statusCode()).as(sp.body()).isEqualTo(200);

        // Round 2: Manager FINAL_APPROVE via API-124
        var r2 = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + f.version() + "/manager-decisions"))
                .header("Authorization", "Bearer " + token(f.manager()))
                .header("Content-Type", "application/json")
                .header("If-Match", VersionEtags.format(f.version(), 2))
                .header("Idempotency-Key", "hist-round-2")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of(
                        "decision", "FINAL_APPROVE",
                        "reason", "All clear"))))
                .build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r2.statusCode()).as(r2.body()).isEqualTo(200);

        int freshBefore = ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(f.author(), 0);
        String beforeDb = dbSnapshot(f.version());

        var body = data(send(path(f.version()), token(f.author()), Map.of()));
        assertThat(body.path("currentState").asString()).isEqualTo("APPROVED");
        assertThat(body.path("currentReviewStage").isNull()).isTrue();
        assertThat(body.path("currentRevision").asLong()).isEqualTo(3L);
        assertThat(body.path("totalElements").asLong()).isEqualTo(2L);
        assertThat(body.path("totalPages").asInt()).isEqualTo(1);

        var items = body.path("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).path("roundNo").asInt()).isEqualTo(1);
        assertThat(items.get(0).path("decision").asString()).isEqualTo("RETURN_TO_STAFF");
        assertThat(items.get(0).path("reason").asString()).isEqualTo("Verify section 3 evidence");
        assertThat(items.get(0).path("resultingState").asString()).isEqualTo("IN_REVIEW");
        assertThat(items.get(0).path("resultingStage").asString()).isEqualTo("STAFF_REVIEW");
        assertThat(items.get(0).path("resultingRevision").asLong()).isEqualTo(1L);
        assertThat(items.get(0).path("evidenceRefs").get(0).asString()).isEqualTo(f.evidence().toString());
        assertThat(items.get(0).path("approverIdentityId").asString()).isEqualTo(f.manager().toString());

        assertThat(items.get(1).path("roundNo").asInt()).isEqualTo(2);
        assertThat(items.get(1).path("decision").asString()).isEqualTo("FINAL_APPROVE");
        assertThat(items.get(1).path("reason").asString()).isEqualTo("All clear");
        assertThat(items.get(1).path("resultingState").asString()).isEqualTo("APPROVED");
        assertThat(items.get(1).path("resultingStage").isNull()).isTrue();
        assertThat(items.get(1).path("resultingRevision").asLong()).isEqualTo(3L);
        assertThat(items.get(1).path("evidenceRefs")).isEmpty();

        // Read-only invariant & no API-039 calls on GET (D4).
        assertThat(ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(f.author(), 0)).isEqualTo(freshBefore);
        assertThat(ReviewAuthorityTestServer.CORRELATIONS.get(f.author())).isEqualTo("liv180-hist");
        assertThat(dbSnapshot(f.version())).isEqualTo(beforeDb);
    }

    @Test
    void deterministicPaginationWithTieBreakersAndLegacyRows_neverDuplicatesOrDrops() throws Exception {
        var f = readable();
        Instant tiedAt = Instant.parse("2026-12-01T12:00:00Z");
        UUID id1 = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID id2 = UUID.fromString("00000000-0000-0000-0000-000000000002");
        UUID id3 = UUID.fromString("00000000-0000-0000-0000-000000000003");

        // Legacy row (round 1, NULL resulting_*) + two tied round 2 rows ordered by decided_at then approval_decision_id
        execute("""
                INSERT INTO document.approval_decisions(approval_decision_id,tenant_id,document_version_id,approver_identity_id,decision,reason,round_no,decided_at)
                VALUES (?,?,?,?,'RETURN_TO_STAFF','legacy',1,?),
                       (?,?,?,?,'RETURN_TO_DEVELOPER','tie-b',2,?),
                       (?,?,?,?,'FINAL_APPROVE',NULL,2,?)
                """,
                id3, f.tenant(), f.version(), f.manager(), Timestamp.from(tiedAt.minusSeconds(10)),
                id2, f.tenant(), f.version(), f.manager(), Timestamp.from(tiedAt),
                id1, f.tenant(), f.version(), f.manager(), Timestamp.from(tiedAt));

        List<String> pagedIds = new ArrayList<>();
        for (int p = 0; p < 3; p++) {
            var page = data(send(path(f.version()) + "?page=" + p + "&size=1", token(f.author()), Map.of()));
            assertThat(page.path("totalElements").asLong()).isEqualTo(3L);
            assertThat(page.path("totalPages").asInt()).isEqualTo(3);
            assertThat(page.path("items")).hasSize(1);
            pagedIds.add(page.path("items").get(0).path("approvalDecisionId").asString());
        }
        assertThat(new HashSet<>(pagedIds)).hasSize(3);
        assertThat(pagedIds).containsExactly(id3.toString(), id1.toString(), id2.toString());

        // Legacy row maps null resulting_* cleanly
        var legacyPage = data(send(path(f.version()) + "?page=0&size=1", token(f.author()), Map.of())).path("items").get(0);
        assertThat(legacyPage.path("resultingState").isNull()).isTrue();
        assertThat(legacyPage.path("resultingStage").isNull()).isTrue();
        assertThat(legacyPage.path("resultingRevision").isNull()).isTrue();
        assertThat(legacyPage.path("evidenceRefs")).isEmpty();

        // Page past end -> 200 empty items with accurate totalElements/totalPages
        var pastEnd = data(send(path(f.version()) + "?page=3&size=1", token(f.author()), Map.of()));
        assertThat(pastEnd.path("items")).isEmpty();
        assertThat(pastEnd.path("totalElements").asLong()).isEqualTo(3L);
        assertThat(pastEnd.path("totalPages").asInt()).isEqualTo(3);
    }

    @Test
    void documentScope_enforcesD4PermissionsAndReturns404OutOfScope() throws Exception {
        var f = readable();

        // Any role with DOCUMENT_READ + WORKSPACE_VIEW can read (no MANAGER or DOCUMENT_FINAL_APPROVE required).
        for (String role : List.of("DEVELOPER", "STAFF", "MANAGER", "TECHNICAL_LEAD")) {
            grantRead(f.author(), f.tenant(), f.workspace(), List.of(role),
                    List.of("DOCUMENT_READ", "WORKSPACE_VIEW"), List.of(f.repository()));
            data(send(path(f.version()), token(f.author()), Map.of()));
        }

        // Missing either DOCUMENT_READ or WORKSPACE_VIEW -> 403 REVIEW_FORBIDDEN
        for (var perms : List.of(List.of("DOCUMENT_READ"), List.of("WORKSPACE_VIEW"), List.of("DOCUMENT_FINAL_APPROVE"))) {
            grantRead(f.author(), f.tenant(), f.workspace(), List.of("MANAGER"), perms, List.of(f.repository()));
            problem(send(path(f.version()), token(f.author()), Map.of()), 403, "REVIEW_FORBIDDEN");
        }

        // Absent version, cross-tenant, wrong workspace, wrong repo -> identical 404 DOCUMENT_VERSION_NOT_FOUND
        grantRead(f.author(), f.tenant(), f.workspace(), List.of("DEVELOPER"),
                List.of("DOCUMENT_READ", "WORKSPACE_VIEW"), List.of(f.repository()));
        problem(send(path(UUID.randomUUID()), token(f.author()), Map.of()), 404, "DOCUMENT_VERSION_NOT_FOUND");
        for (var scope : List.of(
                new UUID[]{UUID.randomUUID(), f.workspace(), f.repository()},
                new UUID[]{f.tenant(), UUID.randomUUID(), f.repository()},
                new UUID[]{f.tenant(), f.workspace(), UUID.randomUUID()})) {
            grantRead(f.author(), scope[0], scope[1], List.of("DEVELOPER"),
                    List.of("DOCUMENT_READ", "WORKSPACE_VIEW"), List.of(scope[2]));
            problem(send(path(f.version()), token(f.author()), Map.of()), 404, "DOCUMENT_VERSION_NOT_FOUND");
        }

        // Repository-free version accessible with workspace grant, 404 with another workspace
        execute("UPDATE document.documents SET repository_connection_id=NULL WHERE document_id=?", f.document());
        grantRead(f.author(), f.tenant(), f.workspace(), List.of("DEVELOPER"),
                List.of("DOCUMENT_READ", "WORKSPACE_VIEW"), List.of());
        data(send(path(f.version()), token(f.author()), Map.of()));
        grantRead(f.author(), f.tenant(), UUID.randomUUID(), List.of("DEVELOPER"),
                List.of("DOCUMENT_READ", "WORKSPACE_VIEW"), List.of());
        problem(send(path(f.version()), token(f.author()), Map.of()), 404, "DOCUMENT_VERSION_NOT_FOUND");
    }

    @Test
    void queryValidationJwtUpstreamFailuresAndTransportErrors_failClosed() throws Exception {
        var f = readable();

        for (String query : List.of("page=-1", "size=0", "size=101", "page=2147483647&size=100",
                "size=abc", "page=", "page=0&page=1", "foo=bar", "sort=DESC")) {
            problem(send(path(f.version()) + "?" + query, token(f.author()), Map.of()), 400, "INVALID_REQUEST");
        }
        problem(send("/api/v1/document-versions/not-a-uuid/approval-history", token(f.author()), Map.of()), 400, "INVALID_REQUEST");

        problem(send(path(f.version()), null, Map.of()), 401, "UNAUTHENTICATED");
        problem(send(path(f.version()), token(f.author()) + "x", Map.of()), 401, "UNAUTHENTICATED");

        for (int status : List.of(401, 403, 503)) {
            ReviewAuthorityTestServer.STATUSES.put(f.author(), status);
            problem(send(path(f.version()), token(f.author()), Map.of()), status,
                    status == 401 ? "UNAUTHENTICATED" : status == 403 ? "REVIEW_FORBIDDEN" : "AUTHORIZATION_UNAVAILABLE");
        }
        ReviewAuthorityTestServer.STATUSES.remove(f.author());
        ReviewAuthorityTestServer.CONTEXTS.put(f.author(), Map.of("identityId", UUID.randomUUID()));
        problem(send(path(f.version()), token(f.author()), Map.of()), 503, "AUTHORIZATION_UNAVAILABLE");

        // 405 & 406
        var postAttempt = http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path(f.version())))
                .header("Authorization", "Bearer " + token(f.author()))
                .header("X-Correlation-ID", "liv180-hist")
                .POST(HttpRequest.BodyPublishers.ofString("{}")).build(), HttpResponse.BodyHandlers.ofString());
        problem(postAttempt, 405, "METHOD_NOT_ALLOWED");
        assertThat(postAttempt.headers().firstValue("Allow").orElseThrow()).contains("GET");
        problem(send(path(f.version()), token(f.author()), Map.of("Accept", "application/xml")), 406, "NOT_ACCEPTABLE");
    }

    @Test
    void rlsPoolReuseAndSanitizedTimeoutRecovery_preserveTenantIsolation() throws Exception {
        var a = readable();
        var b = readable();
        for (var f : List.of(a, b, a)) {
            assertThat(data(send(path(f.version()), token(f.author()), Map.of())).path("versionId").asString())
                    .isEqualTo(f.version().toString());
        }
        try (var c = DriverManager.getConnection(databaseUrl(), "ld_s04_app", runtimePassword())) {
            c.setAutoCommit(false);
            try (var s = c.prepareStatement("SELECT set_config('app.tenant_id',?,true)")) {
                s.setString(1, a.tenant().toString());
                s.execute();
            }
            try (var s = c.prepareStatement("SELECT count(*) FROM document.approval_decisions WHERE tenant_id=?")) {
                s.setObject(1, b.tenant());
                try (var rows = s.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getLong(1)).isZero();
                }
            }
            c.rollback();
        }

        try (var c = admin()) {
            c.setAutoCommit(false);
            try (var s = c.createStatement()) {
                s.execute("LOCK TABLE document.approval_decisions IN ACCESS EXCLUSIVE MODE");
                var response = send(path(a.version()), token(a.author()), Map.of());
                problem(response, 500, "PERSISTENCE_ERROR");
                assertThat(response.body()).doesNotContain("SELECT", "statement timeout", "tenant_id", "approval_decisions");
            } finally {
                c.rollback();
            }
        }
        data(send(path(a.version()), token(a.author()), Map.of()));
    }

    @Test
    void runtimeOpenApi_matchesStaticContractForApi125WithoutCandidateObject() throws Exception {
        var f = readable();
        var actual = json.readTree(send("/v3/api-docs", token(f.author()), Map.of()).body());
        var options = new LoaderOptions();
        options.setMaxAliasesForCollections(1000);
        var expected = json.readTree(json.writeValueAsString(new Yaml(options).load(
                Files.readString(Path.of("../../contracts/openapi/s04-document.yaml")))));

        String path = "/api/v1/document-versions/{versionId}/approval-history";
        var op = actual.path("paths").path(path).path("get");
        var contract = expected.path("paths").path(path).path("get");

        assertThat(op.path("operationId").asString()).isEqualTo("api125_get");
        assertThat(contract.path("operationId").asString()).isEqualTo("api125_get");
        assertThat(op.path("responses").propertyNames())
                .containsExactlyInAnyOrderElementsOf(contract.path("responses").propertyNames());

        var params = new HashSet<String>();
        op.path("parameters").forEach(p -> params.add(p.path("name").asString()));
        assertThat(params).containsExactlyInAnyOrder("versionId", "page", "size");
        assertThat(op.path("responses").path("200").path("headers").propertyNames())
                .containsExactlyInAnyOrder("Cache-Control", "X-Correlation-ID");

        var schemaRef = contract.path("responses").path("200").path("content").path("application/json").path("schema").path("$ref").asString();
        assertThat(schemaRef).doesNotContain("CandidateObject");

        var envelope = resolve(actual, op.path("responses").path("200").path("content").path("application/json").path("schema"));
        assertThat(envelope.path("properties").propertyNames()).containsExactlyInAnyOrder("code", "message", "data");
        var view = resolve(actual, envelope.path("properties").path("data"));
        var expView = expected.path("components").path("schemas").path("ApprovalHistoryView");
        assertThat(view.path("properties").propertyNames())
                .containsExactlyInAnyOrderElementsOf(expView.path("properties").propertyNames());
        var item = resolve(actual, view.path("properties").path("items").path("items"));
        var expItem = expected.path("components").path("schemas").path("ApprovalHistoryItemView");
        assertThat(item.path("properties").propertyNames())
                .containsExactlyInAnyOrderElementsOf(expItem.path("properties").propertyNames());
    }

    private JsonNode resolve(JsonNode document, JsonNode s) {
        while (s.has("$ref")) {
            s = document.at(s.path("$ref").asString().substring(1));
        }
        return s;
    }
}
