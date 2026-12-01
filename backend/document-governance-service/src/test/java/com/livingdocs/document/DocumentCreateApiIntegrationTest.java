package com.livingdocs.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;

import com.livingdocs.document.entity.DocumentAuditEntity;
import com.livingdocs.document.repository.DocumentAuditJpaRepository;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** End-to-end component integration tests for API-100 on real PostgreSQL/RLS, JWKS, and S01 test authority. */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "springdoc.api-docs.enabled=true")
class DocumentCreateApiIntegrationTest extends PostgresTestSupport {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    int port;

    @MockitoSpyBean
    DocumentAuditJpaRepository audits;

    record Fixture(UUID tenant, UUID workspace, UUID collection, UUID repository, UUID actor) {}

    static Fixture seedActiveCollection() throws Exception {
        var f = new Fixture(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        insertCollection(f.collection, f.tenant, f.workspace, "ACTIVE", false);
        allowAuthor(f);
        return f;
    }

    static void insertCollection(UUID collectionId, UUID tenantId, UUID workspaceId, String status, boolean archived)
            throws Exception {
        if (archived) {
            ReviewApiIntegrationTest.execute(
                    "INSERT INTO document.document_collections(collection_id, tenant_id, workspace_id, name, status, archived_at) "
                            + "VALUES (?, ?, ?, 'API-100 Collection', ?, CURRENT_TIMESTAMP)",
                    collectionId,
                    tenantId,
                    workspaceId,
                    status);
        } else {
            ReviewApiIntegrationTest.execute(
                    "INSERT INTO document.document_collections(collection_id, tenant_id, workspace_id, name, status) "
                            + "VALUES (?, ?, ?, 'API-100 Collection', ?)",
                    collectionId,
                    tenantId,
                    workspaceId,
                    status);
        }
    }

    static void allowAuthor(Fixture f) {
        ReviewAuthorityTestServer.CONTEXTS.put(
                f.actor,
                ReviewAuthorityTestServer.context(
                        f.actor,
                        f.tenant,
                        List.of(ReviewAuthorityTestServer.grant(
                                f.workspace,
                                List.of("DEVELOPER"),
                                List.of("WORKSPACE_VIEW", "DOCUMENT_AUTHOR"),
                                List.of(f.repository)))));
    }

    static String token(Fixture f) throws Exception {
        return tokenFor(f.actor);
    }

    static String tokenFor(UUID actorId) throws Exception {
        var claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .audience("s04-test")
                .subject(actorId.toString())
                .expirationTime(Date.from(Instant.now().plusSeconds(600)))
                .build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }

    static HttpResponse<String> post(
            int port,
            Object workspacePath,
            String bearerToken,
            String payload,
            String idempotencyKey,
            String contentType,
            String accept)
            throws Exception {
        var builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/v1/workspaces/" + workspacePath + "/documents"))
                .POST(HttpRequest.BodyPublishers.ofString(payload));
        if (contentType != null) {
            builder.header("Content-Type", contentType);
        }
        if (accept != null) {
            builder.header("Accept", accept);
        }
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        if (idempotencyKey != null) {
            builder.header("Idempotency-Key", idempotencyKey);
        }
        return HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    static String validJson(String title, UUID collectionId, UUID repositoryConnectionId) throws Exception {
        return JSON.writeValueAsString(Map.of(
                "title", title,
                "collectionId", collectionId.toString(),
                "repositoryConnectionId", repositoryConnectionId.toString()));
    }

    static void expectProblem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");
        var root = JSON.readTree(response.body());
        assertThat(root.path("code").asString()).isEqualTo(code);
        assertThat(root.path("status").asInt()).isEqualTo(status);
        assertThat(root.path("correlationId").asString()).isNotBlank();
    }

    static long documentCount(UUID tenantId) throws Exception {
        return ((Number) ReviewApiIntegrationTest.scalar(
                "SELECT count(*) FROM document.documents WHERE tenant_id = ?", tenantId))
                .longValue();
    }

    static long receiptCount(UUID tenantId) throws Exception {
        return ((Number) ReviewApiIntegrationTest.scalar(
                "SELECT count(*) FROM document.document_creation_receipts WHERE tenant_id = ?", tenantId))
                .longValue();
    }

    static long auditCount(UUID tenantId) throws Exception {
        return ((Number) ReviewApiIntegrationTest.scalar(
                "SELECT count(*) FROM document.document_audits WHERE tenant_id = ?", tenantId))
                .longValue();
    }

    @Test
    void happyPath_createsActiveDocumentAuditReceiptAndAllowsDuplicateTitles() throws Exception {
        var f = seedActiveCollection();
        var body = validJson("  Architecture   Overview  ", f.collection, f.repository);

        var first = post(port, f.workspace, token(f), body, "create-doc-1", "application/json", "application/json");
        assertThat(first.statusCode()).as(first.body()).isEqualTo(201);
        assertThat(first.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(first.headers().firstValue("X-Correlation-ID")).isPresent();

        var root = JSON.readTree(first.body());
        assertThat(root.propertyNames()).containsExactlyInAnyOrder("code", "message", "data");
        assertThat(root.path("code").asString()).isEqualTo("DOCUMENT_CREATED");
        assertThat(root.path("message").asString()).isEqualTo("Document created");

        var data = root.path("data");
        assertThat(data.propertyNames())
                .containsExactlyInAnyOrder(
                        "documentId",
                        "workspaceId",
                        "collectionId",
                        "repositoryConnectionId",
                        "title",
                        "ownershipRef",
                        "status");

        UUID documentId = UUID.fromString(data.path("documentId").asString());
        assertThat(first.headers().firstValue("Location")).contains("/api/v1/documents/" + documentId);
        assertThat(data.path("workspaceId").asString()).isEqualTo(f.workspace.toString());
        assertThat(data.path("collectionId").asString()).isEqualTo(f.collection.toString());
        assertThat(data.path("repositoryConnectionId").asString()).isEqualTo(f.repository.toString());
        assertThat(data.path("title").asString()).isEqualTo("Architecture   Overview");
        assertThat(data.path("ownershipRef").asString()).isEqualTo(f.actor.toString());
        assertThat(data.path("status").asString()).isEqualTo("ACTIVE");

        assertThat(documentCount(f.tenant)).isEqualTo(1L);
        assertThat(receiptCount(f.tenant)).isEqualTo(1L);
        assertThat(auditCount(f.tenant)).isEqualTo(1L);
        assertThat(((Number) ReviewApiIntegrationTest.scalar(
                "SELECT count(*) FROM document.document_versions WHERE document_id = ?", documentId))
                .longValue())
                .isZero();
        assertThat(ReviewApiIntegrationTest.scalar(
                "SELECT action FROM document.document_audits WHERE document_id = ?", documentId))
                .isEqualTo("DOCUMENT_CREATED");
        assertThat(ReviewApiIntegrationTest.scalar(
                "SELECT document_version_id FROM document.document_audits WHERE document_id = ?", documentId))
                .isNull();
        assertThat(ReviewApiIntegrationTest.scalar(
                "SELECT previous_state FROM document.document_audits WHERE document_id = ?", documentId))
                .isNull();
        assertThat(ReviewApiIntegrationTest.scalar(
                "SELECT new_state FROM document.document_audits WHERE document_id = ?", documentId))
                .isNull();

        // Duplicate titles are permitted across separate idempotency keys.
        var second = post(port, f.workspace, token(f), body, "create-doc-2", "application/json", "application/json");
        assertThat(second.statusCode()).as(second.body()).isEqualTo(201);
        UUID secondId = UUID.fromString(JSON.readTree(second.body()).path("data").path("documentId").asString());
        assertThat(secondId).isNotEqualTo(documentId);
        assertThat(documentCount(f.tenant)).isEqualTo(2L);
    }

    @Test
    void validationAndTransportErrors_returnExpectedProblemsAndPersistNothing() throws Exception {
        var f = seedActiveCollection();
        String okBody = validJson("Valid Title", f.collection, f.repository);

        // Missing Authorization -> 401 + WWW-Authenticate
        var unauth = post(port, f.workspace, null, okBody, "k-unauth", "application/json", "application/json");
        assertThat(unauth.statusCode()).isEqualTo(401);
        assertThat(unauth.headers().firstValue("WWW-Authenticate")).isPresent();

        // Missing or invalid Idempotency-Key -> 400 INVALID_REQUEST
        expectProblem(
                post(port, f.workspace, token(f), okBody, null, "application/json", "application/json"),
                400,
                "INVALID_REQUEST");
        expectProblem(
                post(port, f.workspace, token(f), okBody, "bad key", "application/json", "application/json"),
                400,
                "INVALID_REQUEST");
        expectProblem(
                post(port, f.workspace, token(f), okBody, "k".repeat(129), "application/json", "application/json"),
                400,
                "INVALID_REQUEST");
        expectProblem(
                post(port, f.workspace, token(f), okBody, "bad/key", "application/json", "application/json"),
                400,
                "INVALID_REQUEST");

        // Invalid path UUID -> 400 INVALID_REQUEST
        expectProblem(
                post(port, "not-a-uuid", token(f), okBody, "k-path", "application/json", "application/json"),
                400,
                "INVALID_REQUEST");

        // Unknown JSON field -> 400 INVALID_REQUEST without echoing field name
        String withExtraField = """
                {"title":"Valid","collectionId":"%s","repositoryConnectionId":"%s","templateId":"%s"}
                """.formatted(f.collection, f.repository, UUID.randomUUID());
        var unknownResp =
                post(port, f.workspace, token(f), withExtraField, "k-extra", "application/json", "application/json");
        expectProblem(unknownResp, 400, "INVALID_REQUEST");

        // Bad titles -> 400 INVALID_REQUEST
        for (String badTitle : List.of("   ", "Line1\nLine2", "Tab\tHere", "x".repeat(501))) {
            expectProblem(
                    post(
                            port,
                            f.workspace,
                            token(f),
                            validJson(badTitle, f.collection, f.repository),
                            "k-title",
                            "application/json",
                            "application/json"),
                    400,
                    "INVALID_REQUEST");
        }

        // Unsupported media type -> 415, Not acceptable -> 406
        expectProblem(
                post(port, f.workspace, token(f), okBody, "k-415", "text/plain", "application/json"),
                415,
                "UNSUPPORTED_MEDIA_TYPE");
        expectProblem(
                post(port, f.workspace, token(f), okBody, "k-406", "application/json", "text/plain"),
                406,
                "NOT_ACCEPTABLE");

        assertThat(documentCount(f.tenant)).isZero();
        assertThat(receiptCount(f.tenant)).isZero();
        assertThat(auditCount(f.tenant)).isZero();
    }

    @Test
    void accessContextRequiresDeveloperPermissionsAndRepositoryInTheSameWorkspaceGrant() throws Exception {
        var f = seedActiveCollection();
        var permissions = List.of("WORKSPACE_VIEW", "DOCUMENT_AUTHOR");
        var developer = List.of("DEVELOPER");
        var repositories = List.of(f.repository);
        var deniedContexts = List.of(
                List.of(),
                List.of(ReviewAuthorityTestServer.grant(UUID.randomUUID(), developer, permissions, repositories)),
                List.of(ReviewAuthorityTestServer.grant(f.workspace, List.of("STAFF"), permissions, repositories)),
                List.of(ReviewAuthorityTestServer.grant(f.workspace, developer, List.of("DOCUMENT_AUTHOR"), repositories)),
                List.of(ReviewAuthorityTestServer.grant(f.workspace, developer, List.of("WORKSPACE_VIEW"), repositories)),
                List.of(ReviewAuthorityTestServer.grant(f.workspace, developer, permissions, List.of())));

        // Fresh ALLOW must not replace the local role/scope guards from API-038.
        ReviewAuthorityTestServer.FRESH_DECISIONS.put(f.actor, "ALLOW");
        try {
            for (int i = 0; i < deniedContexts.size(); i++) {
                ReviewAuthorityTestServer.CONTEXTS.put(f.actor,
                        ReviewAuthorityTestServer.context(f.actor, f.tenant, deniedContexts.get(i)));
                expectProblem(post(port, f.workspace, token(f),
                                validJson("Scope guard", f.collection, f.repository), "denied-scope-" + i,
                                "application/json", "application/json"),
                        403, "DOCUMENT_CREATION_FORBIDDEN");
            }
        } finally {
            ReviewAuthorityTestServer.FRESH_DECISIONS.remove(f.actor);
            allowAuthor(f);
        }
        assertThat(ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(f.actor, 0)).isZero();
        assertThat(documentCount(f.tenant)).isZero();
        assertThat(receiptCount(f.tenant)).isZero();
        assertThat(auditCount(f.tenant)).isZero();
    }

    @Test
    void multiRoleDeveloperCanCreateAndReplayButLosingDeveloperRoleBlocksReplay() throws Exception {
        var f = seedActiveCollection();
        ReviewAuthorityTestServer.CONTEXTS.put(f.actor, ReviewAuthorityTestServer.context(f.actor, f.tenant,
                List.of(ReviewAuthorityTestServer.grant(f.workspace, List.of("STAFF", "DEVELOPER"),
                        List.of("WORKSPACE_VIEW", "DOCUMENT_AUTHOR"), List.of(f.repository)))));
        String payload = validJson("Multi-role author", f.collection, f.repository);
        String bearer = token(f);
        var created = post(port, f.workspace, bearer, payload, "multi-role-author", "application/json", "application/json");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        var replay = post(port, f.workspace, bearer, payload, "multi-role-author", "application/json", "application/json");
        assertThat(replay.statusCode()).as(replay.body()).isEqualTo(201);
        assertThat(replay.body()).isEqualTo(created.body());
        assertThat(ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(f.actor, 0)).isEqualTo(2);

        // Keep fresh ALLOW and all scope/permission fields; removing DEVELOPER alone must deny replay.
        ReviewAuthorityTestServer.CONTEXTS.put(f.actor, ReviewAuthorityTestServer.context(f.actor, f.tenant,
                List.of(ReviewAuthorityTestServer.grant(f.workspace, List.of("STAFF"),
                        List.of("WORKSPACE_VIEW", "DOCUMENT_AUTHOR"), List.of(f.repository)))));
        expectProblem(post(port, f.workspace, bearer, payload, "multi-role-author", "application/json", "application/json"),
                403, "DOCUMENT_CREATION_FORBIDDEN");
        assertThat(ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(f.actor, 0)).isEqualTo(2);
        assertThat(documentCount(f.tenant)).isEqualTo(1);
        assertThat(receiptCount(f.tenant)).isEqualTo(1);
        assertThat(auditCount(f.tenant)).isEqualTo(1);
    }

    @Test
    void s01FailuresAndDenials_failClosedWithoutLeakingCollectionExistence() throws Exception {
        var f = seedActiveCollection();
        String missingCollectionBody = validJson("Probe", UUID.randomUUID(), f.repository);
        String validBody = validJson("Valid", f.collection, f.repository);

        try {
            // API-038 401 -> 401 UNAUTHENTICATED + WWW-Authenticate: Bearer
            ReviewAuthorityTestServer.STATUSES.put(f.actor, 401);
            var unauth = post(port, f.workspace, token(f), validBody, "k-38-401", "application/json", "application/json");
            expectProblem(unauth, 401, "UNAUTHENTICATED");
            assertThat(unauth.headers().firstValue("WWW-Authenticate")).contains("Bearer");

            // API-038 503 -> 503 AUTHORIZATION_UNAVAILABLE
            ReviewAuthorityTestServer.STATUSES.put(f.actor, 503);
            expectProblem(
                    post(port, f.workspace, token(f), validBody, "k-38-503", "application/json", "application/json"),
                    503,
                    "AUTHORIZATION_UNAVAILABLE");
            ReviewAuthorityTestServer.STATUSES.remove(f.actor);

            // API-039 DENY -> 403 DOCUMENT_CREATION_FORBIDDEN even when collectionId does not exist
            ReviewAuthorityTestServer.FRESH_DECISIONS.put(f.actor, "DENY");
            expectProblem(
                    post(
                            port,
                            f.workspace,
                            token(f),
                            missingCollectionBody,
                            "k-39-deny",
                            "application/json",
                            "application/json"),
                    403,
                    "DOCUMENT_CREATION_FORBIDDEN");
            ReviewAuthorityTestServer.FRESH_DECISIONS.remove(f.actor);

            // API-039 503 -> 503 AUTHORIZATION_UNAVAILABLE
            ReviewAuthorityTestServer.FRESH_STATUSES.put(f.actor, 503);
            expectProblem(
                    post(port, f.workspace, token(f), validBody, "k-39-503", "application/json", "application/json"),
                    503,
                    "AUTHORIZATION_UNAVAILABLE");
        } finally {
            ReviewAuthorityTestServer.STATUSES.remove(f.actor);
            ReviewAuthorityTestServer.FRESH_DECISIONS.remove(f.actor);
            ReviewAuthorityTestServer.FRESH_STATUSES.remove(f.actor);
        }

        assertThat(documentCount(f.tenant)).isZero();
        assertThat(receiptCount(f.tenant)).isZero();
        assertThat(auditCount(f.tenant)).isZero();
    }

    @Test
    void collectionScopeAndEligibility_enforce404And409IncludingConcurrentArchivalRace() throws Exception {
        var f = seedActiveCollection();

        // 1) Absent collection -> 404 COLLECTION_NOT_FOUND
        expectProblem(
                post(
                        port,
                        f.workspace,
                        token(f),
                        validJson("Absent", UUID.randomUUID(), f.repository),
                        "k-absent",
                        "application/json",
                        "application/json"),
                404,
                "COLLECTION_NOT_FOUND");

        // 2) Collection in another workspace of same tenant -> 404 COLLECTION_NOT_FOUND
        UUID otherWorkspaceCollection = UUID.randomUUID();
        insertCollection(otherWorkspaceCollection, f.tenant, UUID.randomUUID(), "ACTIVE", false);
        expectProblem(
                post(
                        port,
                        f.workspace,
                        token(f),
                        validJson("OtherWs", otherWorkspaceCollection, f.repository),
                        "k-other-ws",
                        "application/json",
                        "application/json"),
                404,
                "COLLECTION_NOT_FOUND");

        // 3) Collection in another tenant -> 404 COLLECTION_NOT_FOUND
        UUID otherTenantCollection = UUID.randomUUID();
        insertCollection(otherTenantCollection, UUID.randomUUID(), f.workspace, "ACTIVE", false);
        expectProblem(
                post(
                        port,
                        f.workspace,
                        token(f),
                        validJson("OtherTenant", otherTenantCollection, f.repository),
                        "k-other-tenant",
                        "application/json",
                        "application/json"),
                404,
                "COLLECTION_NOT_FOUND");

        // 4) In-scope collection with status ARCHIVED -> 409 COLLECTION_NOT_ACTIVE
        UUID archivedStatusCollection = UUID.randomUUID();
        insertCollection(archivedStatusCollection, f.tenant, f.workspace, "ARCHIVED", false);
        expectProblem(
                post(
                        port,
                        f.workspace,
                        token(f),
                        validJson("StatusArchived", archivedStatusCollection, f.repository),
                        "k-status-archived",
                        "application/json",
                        "application/json"),
                409,
                "COLLECTION_NOT_ACTIVE");

        // 5) In-scope collection ACTIVE but archived_at IS NOT NULL -> 409 COLLECTION_NOT_ACTIVE
        UUID archivedAtCollection = UUID.randomUUID();
        insertCollection(archivedAtCollection, f.tenant, f.workspace, "ACTIVE", true);
        expectProblem(
                post(
                        port,
                        f.workspace,
                        token(f),
                        validJson("TimestampArchived", archivedAtCollection, f.repository),
                        "k-ts-archived",
                        "application/json",
                        "application/json"),
                409,
                "COLLECTION_NOT_ACTIVE");

        // 6) Collection archived after S01 API-039 ALLOW and before write TX -> 409 COLLECTION_NOT_ACTIVE
        ReviewAuthorityTestServer.AFTER_EVALUATION.put(f.actor, () -> {
            try {
                ReviewApiIntegrationTest.execute(
                        "UPDATE document.document_collections SET status = 'ARCHIVED', archived_at = CURRENT_TIMESTAMP WHERE collection_id = ?",
                        f.collection);
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        });
        expectProblem(
                post(
                        port,
                        f.workspace,
                        token(f),
                        validJson("RaceArchived", f.collection, f.repository),
                        "k-race-archived",
                        "application/json",
                        "application/json"),
                409,
                "COLLECTION_NOT_ACTIVE");

        assertThat(documentCount(f.tenant)).isZero();
        assertThat(receiptCount(f.tenant)).isZero();
        assertThat(auditCount(f.tenant)).isZero();
    }

    @Test
    void idempotencyReplayConflictScopeIsolationAndPermissionRevocation() throws Exception {
        var f = seedActiveCollection();
        int freshCallsBefore = ReviewAuthorityTestServer.FRESH_CALLS.getOrDefault(f.actor, 0);

        // Initial create with padded title
        var created = post(
                port,
                f.workspace,
                token(f),
                validJson("  Canonical Title  ", f.collection, f.repository),
                "idem-1",
                "application/json",
                "application/json");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String createdLocation = created.headers().firstValue("Location").orElseThrow();

        // Canonical replay (trimmed equivalent title) returns exact snapshot & Location while calling fresh S01
        var replay = post(
                port,
                f.workspace,
                token(f),
                validJson("Canonical Title", f.collection, f.repository),
                "idem-1",
                "application/json",
                "application/json");
        assertThat(replay.statusCode()).isEqualTo(201);
        assertThat(replay.headers().firstValue("Location")).contains(createdLocation);
        assertThat(replay.body()).isEqualTo(created.body());
        assertThat(ReviewAuthorityTestServer.FRESH_CALLS.get(f.actor)).isEqualTo(freshCallsBefore + 2);

        // Changed title, collectionId, or repositoryConnectionId -> 409 IDEMPOTENCY_CONFLICT
        expectProblem(
                post(
                        port,
                        f.workspace,
                        token(f),
                        validJson("Different Title", f.collection, f.repository),
                        "idem-1",
                        "application/json",
                        "application/json"),
                409,
                "IDEMPOTENCY_CONFLICT");
        expectProblem(
                post(
                        port,
                        f.workspace,
                        token(f),
                        validJson("Canonical Title", UUID.randomUUID(), f.repository),
                        "idem-1",
                        "application/json",
                        "application/json"),
                409,
                "IDEMPOTENCY_CONFLICT");
        // Authorize both repositories so this checks payload conflict rather than missing access.
        UUID otherRepo = UUID.randomUUID();
        ReviewAuthorityTestServer.CONTEXTS.put(f.actor, ReviewAuthorityTestServer.context(f.actor, f.tenant,
                List.of(ReviewAuthorityTestServer.grant(f.workspace, List.of("DEVELOPER"),
                        List.of("WORKSPACE_VIEW", "DOCUMENT_AUTHOR"), List.of(f.repository, otherRepo)))));
        expectProblem(
                post(
                        port,
                        f.workspace,
                        token(f),
                        validJson("Canonical Title", f.collection, otherRepo),
                        "idem-1",
                        "application/json",
                        "application/json"),
                409,
                "IDEMPOTENCY_CONFLICT");
        allowAuthor(f);

        // Same key by another actor in same workspace creates a separate document
        UUID secondActor = UUID.randomUUID();
        ReviewAuthorityTestServer.CONTEXTS.put(
                secondActor,
                ReviewAuthorityTestServer.context(
                        secondActor,
                        f.tenant,
                        List.of(ReviewAuthorityTestServer.grant(
                                f.workspace,
                                List.of("DEVELOPER"),
                                List.of("WORKSPACE_VIEW", "DOCUMENT_AUTHOR"),
                                List.of(f.repository)))));
        var otherActorCreate = post(
                port,
                f.workspace,
                tokenFor(secondActor),
                validJson("Canonical Title", f.collection, f.repository),
                "idem-1",
                "application/json",
                "application/json");
        assertThat(otherActorCreate.statusCode()).isEqualTo(201);
        assertThat(JSON.readTree(otherActorCreate.body()).path("data").path("documentId").asString())
                .isNotEqualTo(JSON.readTree(created.body()).path("data").path("documentId").asString());

        // Same key in another workspace of same actor creates a separate document
        UUID secondWorkspace = UUID.randomUUID();
        UUID secondCollection = UUID.randomUUID();
        insertCollection(secondCollection, f.tenant, secondWorkspace, "ACTIVE", false);
        ReviewAuthorityTestServer.CONTEXTS.put(
                f.actor,
                ReviewAuthorityTestServer.context(
                        f.actor,
                        f.tenant,
                        List.of(
                                ReviewAuthorityTestServer.grant(
                                        f.workspace,
                                        List.of("DEVELOPER"),
                                        List.of("WORKSPACE_VIEW", "DOCUMENT_AUTHOR"),
                                        List.of(f.repository)),
                                ReviewAuthorityTestServer.grant(
                                        secondWorkspace,
                                        List.of("DEVELOPER"),
                                        List.of("WORKSPACE_VIEW", "DOCUMENT_AUTHOR"),
                                        List.of(f.repository)))));
        var otherWsCreate = post(
                port,
                secondWorkspace,
                token(f),
                validJson("Canonical Title", secondCollection, f.repository),
                "idem-1",
                "application/json",
                "application/json");
        assertThat(otherWsCreate.statusCode()).isEqualTo(201);

        // Permission revoked before replay -> 403 DOCUMENT_CREATION_FORBIDDEN; S01 503 -> 503 AUTHORIZATION_UNAVAILABLE
        try {
            ReviewAuthorityTestServer.FRESH_DECISIONS.put(f.actor, "DENY");
            expectProblem(
                    post(
                            port,
                            f.workspace,
                            token(f),
                            validJson("Canonical Title", f.collection, f.repository),
                            "idem-1",
                            "application/json",
                            "application/json"),
                    403,
                    "DOCUMENT_CREATION_FORBIDDEN");
            ReviewAuthorityTestServer.FRESH_DECISIONS.remove(f.actor);

            ReviewAuthorityTestServer.FRESH_STATUSES.put(f.actor, 503);
            expectProblem(
                    post(
                            port,
                            f.workspace,
                            token(f),
                            validJson("Canonical Title", f.collection, f.repository),
                            "idem-1",
                            "application/json",
                            "application/json"),
                    503,
                    "AUTHORIZATION_UNAVAILABLE");
        } finally {
            ReviewAuthorityTestServer.FRESH_DECISIONS.remove(f.actor);
            ReviewAuthorityTestServer.FRESH_STATUSES.remove(f.actor);
        }

        // Archiving the collection AFTER initial creation still permits exact replay
        ReviewApiIntegrationTest.execute(
                "UPDATE document.document_collections SET status = 'ARCHIVED', archived_at = CURRENT_TIMESTAMP WHERE collection_id = ?",
                f.collection);
        var replayAfterArchive = post(
                port,
                f.workspace,
                token(f),
                validJson("Canonical Title", f.collection, f.repository),
                "idem-1",
                "application/json",
                "application/json");
        assertThat(replayAfterArchive.statusCode()).isEqualTo(201);
        assertThat(replayAfterArchive.body()).isEqualTo(created.body());

        assertThat(documentCount(f.tenant)).isEqualTo(3L);
        assertThat(receiptCount(f.tenant)).isEqualTo(3L);
        assertThat(auditCount(f.tenant)).isEqualTo(3L);
    }

    @Test
    void concurrentIdempotentRetries_coalesceIntoSingleDocumentReceiptAndAudit() throws Exception {
        var f = seedActiveCollection();
        String payload = validJson("Concurrent Doc", f.collection, f.repository);

        List<Future<HttpResponse<String>>> results;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = new ArrayList<Callable<HttpResponse<String>>>();
            for (int i = 0; i < 4; i++) {
                tasks.add(() -> post(
                        port, f.workspace, token(f), payload, "concurrent-idem", "application/json", "application/json"));
            }
            results = pool.invokeAll(tasks);
        }

        String expectedBody = null;
        String expectedLocation = null;
        for (var future : results) {
            var response = future.get();
            assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
            if (expectedBody == null) {
                expectedBody = response.body();
                expectedLocation = response.headers().firstValue("Location").orElseThrow();
            } else {
                assertThat(response.body()).isEqualTo(expectedBody);
                assertThat(response.headers().firstValue("Location")).contains(expectedLocation);
            }
        }

        assertThat(documentCount(f.tenant)).isEqualTo(1L);
        assertThat(receiptCount(f.tenant)).isEqualTo(1L);
        assertThat(auditCount(f.tenant)).isEqualTo(1L);
    }

    @Test
    void auditFailure_rollsBackDocumentAndReceiptAtomicallyWithoutSqlLeak() throws Exception {
        var f = seedActiveCollection();
        doThrow(new DataIntegrityViolationException("simulated audit failure constraint=document_audits_pkey"))
                .when(audits)
                .saveAndFlush(argThat((DocumentAuditEntity audit) -> audit != null
                        && "DOCUMENT_CREATED".equals(audit.getAction())
                        && f.repository.equals(audit.getRepositoryConnectionId())));

        var response = post(
                port,
                f.workspace,
                token(f),
                validJson("Rollback Doc", f.collection, f.repository),
                "rollback-key",
                "application/json",
                "application/json");
        expectProblem(response, 500, "PERSISTENCE_ERROR");
        assertThat(response.body()).doesNotContain("document_audits_pkey").doesNotContain("SQL");

        assertThat(documentCount(f.tenant)).isZero();
        assertThat(receiptCount(f.tenant)).isZero();
        assertThat(auditCount(f.tenant)).isZero();
    }

    @Test
    void runtimeOpenApi_matchesApi100ContractInS04DocumentYaml() throws Exception {
        var f = seedActiveCollection();
        var docsUri = URI.create("http://127.0.0.1:" + port + "/v3/api-docs");
        var docsResponse = HTTP.send(
                HttpRequest.newBuilder(docsUri).header("Authorization", "Bearer " + token(f)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(docsResponse.statusCode()).as(docsResponse.body()).isEqualTo(200);

        var runtime = JSON.readTree(docsResponse.body());
        var loaderOptions = new LoaderOptions();
        loaderOptions.setMaxAliasesForCollections(500);
        var expectedSpec = JSON.readTree(JSON.writeValueAsString(
                new Yaml(loaderOptions).load(Files.readString(Path.of("../../contracts/openapi/s04-document.yaml")))));

        String path = "/api/v1/workspaces/{workspaceId}/documents";
        var actualPost = runtime.path("paths").path(path).path("post");
        var expectedPost = expectedSpec.path("paths").path(path).path("post");

        assertThat(actualPost.path("operationId").asString()).isEqualTo(expectedPost.path("operationId").asString());
        assertThat(actualPost.path("responses").propertyNames())
                .containsExactlyInAnyOrderElementsOf(expectedPost.path("responses").propertyNames());

        boolean idempotencyRequired = false;
        String idempotencyPattern = null;
        for (var param : actualPost.path("parameters")) {
            if ("Idempotency-Key".equals(param.path("name").asString())) {
                idempotencyRequired = param.path("required").asBoolean();
                idempotencyPattern = param.path("schema").path("pattern").asString();
            }
        }
        assertThat(idempotencyRequired).isTrue();
        assertThat(idempotencyPattern).isEqualTo("^[A-Za-z0-9._:-]{1,128}$");

        var requestSchema = resolveSchema(
                runtime, actualPost.path("requestBody").path("content").path("application/json").path("schema"));
        var expectedRequest = expectedSpec.path("components").path("schemas").path("DocumentCreateRequest");
        assertThat(requestSchema.path("additionalProperties").asBoolean()).isFalse();
        assertThat(requestSchema.path("properties").propertyNames())
                .containsExactlyInAnyOrderElementsOf(expectedRequest.path("properties").propertyNames());
        assertThat(toStringList(requestSchema.path("required")))
                .containsExactlyInAnyOrderElementsOf(toStringList(expectedRequest.path("required")));

        var created201 = actualPost.path("responses").path("201");
        assertThat(created201.path("headers").propertyNames())
                .containsExactlyInAnyOrder("Location", "Cache-Control", "X-Correlation-ID");
        var envelope = resolveSchema(
                runtime, created201.path("content").path("application/json").path("schema"));
        assertThat(envelope.path("properties").propertyNames()).containsExactlyInAnyOrder("code", "message", "data");
        var dataSchema = resolveSchema(runtime, envelope.path("properties").path("data"));
        var expectedData = expectedSpec.path("components").path("schemas").path("DocumentCreatedResponse");
        assertThat(dataSchema.path("properties").propertyNames())
                .containsExactlyInAnyOrderElementsOf(expectedData.path("properties").propertyNames());

        for (String status : List.of("400", "401", "403", "404", "405", "406", "409", "415", "500", "503")) {
            var errorResp = actualPost.path("responses").path(status);
            assertThat(errorResp.path("content").propertyNames()).containsExactly("application/problem+json");
            var problemSchema = resolveSchema(
                    runtime, errorResp.path("content").path("application/problem+json").path("schema"));
            var expectedProblem = expectedSpec.path("components").path("schemas").path("DocumentCreateProblem");
            assertThat(problemSchema.path("properties").propertyNames())
                    .containsExactlyInAnyOrderElementsOf(expectedProblem.path("properties").propertyNames());
        }
        assertThat(actualPost.path("responses").path("401").path("headers").propertyNames())
                .containsExactly("WWW-Authenticate");
    }

    private static JsonNode resolveSchema(JsonNode root, JsonNode schema) {
        while (schema.has("$ref")) {
            schema = root.at(schema.path("$ref").asString().substring(1));
        }
        return schema;
    }

    private static List<String> toStringList(JsonNode arrayNode) {
        var list = new ArrayList<String>();
        arrayNode.forEach(item -> list.add(item.asString()));
        return list;
    }
}
