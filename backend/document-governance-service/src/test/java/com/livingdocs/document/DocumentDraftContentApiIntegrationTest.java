package com.livingdocs.document;

import com.livingdocs.document.client.DocumentDraftSourceResolver;
import com.livingdocs.document.client.DocumentDraftSourceResolver.Selection;
import com.livingdocs.document.client.DocumentDraftSourceResolver.Snapshot;
import com.livingdocs.document.controller.VersionEtags;
import com.livingdocs.document.entity.DocumentAuditEntity;
import com.livingdocs.document.repository.DocumentAuditJpaRepository;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static com.livingdocs.document.ReviewApiIntegrationTest.Fixture;
import static com.livingdocs.document.ReviewApiIntegrationTest.execute;
import static com.livingdocs.document.ReviewApiIntegrationTest.fixture;
import static com.livingdocs.document.ReviewApiIntegrationTest.scalar;
import static com.livingdocs.document.ReviewCommentsApiIntegrationTest.grant;
import static com.livingdocs.document.ReviewCommentsApiIntegrationTest.tokenFor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Real S04 HTTP and PostgreSQL, with test-only S01 and source resolution. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.import=", "springdoc.api-docs.enabled=true"})
class DocumentDraftContentApiIntegrationTest extends PostgresTestSupport {
    private static final String SHA = "a".repeat(40);
    private static final String INITIAL_CONTENT = "Original Draft";
    private static final String CORRELATION = "liv164-api107";
    private static final String EDIT_ACTION = "DOCUMENT_DRAFT_CONTENT_UPDATED";
    @LocalServerPort int port;
    @MockitoBean DocumentDraftSourceResolver resolver;
    @MockitoSpyBean DocumentAuditJpaRepository audits;
    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = new JsonMapper();

    @DynamicPropertySource
    static void submitAuthority(DynamicPropertyRegistry properties) {
        properties.add("livingdocs.submit.access-context-uri", ReviewAuthorityTestServer::uri);
        properties.add("livingdocs.submit.allow-insecure-http", () -> true);
    }

    @BeforeEach
    void prepareResolver() {
        when(resolver.resolve(any(), anyString())).thenAnswer(call -> {
            Selection target = call.getArgument(0);
            return new Snapshot(target.scope(), target.targetKind(), target.targetRef(), SHA, "fixture-config");
        });
    }

    @Test
    void collaboratorCanEditAndResubmitReturnedDraftWithAttributionAndHistory() throws Exception {
        var draft = createDraft();
        var editor = authorFor(draft.creator());
        var original = data(read(draft, editor), 200);
        String evidence = (String) scalar("SELECT source_ref FROM document.document_evidence_refs WHERE document_version_id=?", draft.id());
        String edited = "  # Nội dung mới\n\nCập nhật.  \n";
        var update = patch(draft, editor, etag(read(draft, editor)), body(edited));
        assertThat(code(update, 200)).isEqualTo(EDIT_ACTION);
        assertThat(etag(update)).isEqualTo(VersionEtags.format(draft.id(), 1));
        assertThat(update.headers().firstValue("Cache-Control")).contains("no-store");
        var first = data(read(draft, editor), 200);
        assertThat(first.path("content").asString()).isEqualTo(edited);
        assertThat(first.path("contentFormat").asString()).isEqualTo("TEXT");
        assertThat(first.path("contentRevisionNo").asInt()).isEqualTo(2);
        assertThat(first.path("creatorActorRef")).isEqualTo(original.path("creatorActorRef"));
        assertThat(first.path("initiatedByIdentityId")).isEqualTo(original.path("initiatedByIdentityId"));
        assertThat(first.path("editorIdentityId").asString()).isEqualTo(editor.actor().toString());
        for (String field : List.of("sourceSha", "sourceTargetKind", "sourceTargetRef", "sourceComparisonSha",
                "sourceConfigRevision", "sourceCapturedAt", "templateVersionId")) {
            assertThat(first.path(field)).isEqualTo(original.path(field));
        }
        assertThat(scalar("SELECT source_ref FROM document.document_evidence_refs WHERE document_version_id=?", draft.id()))
                .isEqualTo(evidence);
        var submitted = submit(draft, editor, etag(update), "submit-1");
        assertThat(data(submitted, 200).path("reviewStage").asString()).isEqualTo("STAFF_REVIEW");

        var staff = newActor(draft.creator());
        grant(staff, staff.tenant(), staff.workspace(), List.of("STAFF"),
                List.of("WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_STAFF_REVIEW"), List.of(staff.repository()));
        var returned = send("POST", draft.path() + "/staff-decisions", staff,
                "{\"decision\":\"RETURN_FOR_REVISION\",\"feedback\":\"Revise the draft.\"}",
                Map.of("If-Match", etag(submitted), "Idempotency-Key", "return"));
        assertThat(data(returned, 200).path("state").asString()).isEqualTo("DRAFT");
        var nextEditor = authorFor(draft.creator());
        var second = patch(draft, nextEditor, etag(returned), body("Revised after review"));
        assertThat(data(second, 200).path("versionId").asString()).isEqualTo(draft.id().toString());
        assertThat(data(submit(draft, nextEditor, etag(second), "submit-2"), 200).path("reviewStage").asString())
                .isEqualTo("STAFF_REVIEW");
        assertThat(scalar("SELECT editor_identity_id FROM document.content_revisions WHERE document_version_id=? AND revision_no=2", draft.id()))
                .isEqualTo(editor.actor());

        var history = data(send("GET", draft.path() + "/review-history", staff, null, Map.of()), 200).path("items");
        var audit = history.values().stream().filter(row -> EDIT_ACTION.equals(row.path("action").asString()))
                .filter(row -> row.path("newRevision").asLong() == 1).findFirst().orElseThrow();
        assertThat(audit.path("previousRevision").asLong(-1)).isZero();
        assertThat(audit.path("previousReviewStage").isNull()).isTrue();
        assertThat(audit.path("newReviewStage").isNull()).isTrue();
        var metadata = json.readTree((String) scalar("""
                SELECT metadata::text FROM document.document_audits
                WHERE document_version_id=? AND action=? AND metadata->>'newRevision'='1'
                """, draft.id(), EDIT_ACTION));
        assertThat(metadata.propertyNames()).contains("previousRevision", "newRevision", "previousReviewStage", "newReviewStage");
        assertThat(metadata.path("previousReviewStage").isNull()).isTrue();
        assertThat(metadata.path("newReviewStage").isNull()).isTrue();
        verify(resolver).resolve(any(), anyString());
    }

    @Test
    void noOpNeedsCurrentEtagAndDoesNotChangeAttributionOrAudit() throws Exception {
        var draft = createDraft();
        var editor = authorFor(draft.creator());
        var old = etag(read(draft, editor));
        var noOp = patch(draft, editor, old, body(INITIAL_CONTENT));
        assertThat(code(noOp, 200)).isEqualTo("DOCUMENT_DRAFT_CONTENT_UNCHANGED");
        assertThat(etag(noOp)).isEqualTo(VersionEtags.format(draft.id(), 0));
        assertCounts(draft, 1, 0);
        assertThat(data(read(draft, editor), 200).path("editorIdentityId").asString()).isEqualTo(draft.creator().actor().toString());
        var edit = patch(draft, editor, old, body("Changed"));
        assertThat(code(edit, 200)).isEqualTo(EDIT_ACTION);
        problem(patch(draft, editor, old, body("Changed")), 412, "REVISION_CONFLICT");
        assertThat(code(patch(draft, editor, etag(edit), body("Changed")), 200))
                .isEqualTo("DOCUMENT_DRAFT_CONTENT_UNCHANGED");
        assertCounts(draft, 2, 1);
    }

    @Test
    void scopeAndAuthorizationFailuresDoNotChangeDraft() throws Exception {
        var draft = createDraft();
        var editor = authorFor(draft.creator());
        String tag = etag(read(draft, editor));
        problem(patch(draft, null, tag, body("Edit")), 401, "UNAUTHENTICATED");
        problem(patch(draft, fixture(), tag, body("Edit")), 404, "DOCUMENT_VERSION_NOT_FOUND");
        grant(editor, editor.tenant(), editor.workspace(), List.of("DEVELOPER"),
                List.of("WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_AUTHOR"), List.of(UUID.randomUUID()));
        problem(patch(draft, editor, tag, body("Edit")), 404, "DOCUMENT_VERSION_NOT_FOUND");
        grant(editor, editor.tenant(), editor.workspace(), List.of("DEVELOPER"),
                List.of("WORKSPACE_VIEW", "DOCUMENT_READ"), List.of(editor.repository()));
        problem(patch(draft, editor, tag, body("Edit")), 403, "REVIEW_FORBIDDEN");
        grantAuthor(editor);
        ReviewAuthorityTestServer.FRESH_DECISIONS.put(editor.actor(), "DENY");
        try {
            problem(patch(draft, editor, tag, body(INITIAL_CONTENT)), 403, "REVIEW_FORBIDDEN");
        } finally {
            ReviewAuthorityTestServer.FRESH_DECISIONS.remove(editor.actor());
        }
        ReviewAuthorityTestServer.FRESH_STATUSES.put(editor.actor(), 503);
        try {
            problem(patch(draft, editor, tag, body("Edit")), 503, "AUTHORIZATION_UNAVAILABLE");
        } finally {
            ReviewAuthorityTestServer.FRESH_STATUSES.remove(editor.actor());
        }
        assertCounts(draft, 1, 0);
    }

    @Test
    void revalidatingVersionAndLegacyDraftsAreRejected() throws Exception {
        var draft = createDraft();
        var creator = draft.creator();
        String tag = etag(read(draft, creator));
        execute("UPDATE document.document_versions SET state='NEEDS_REVALIDATION' WHERE document_version_id=?", draft.id());
        problem(patch(draft, creator, tag, body("Edit")), 409, "STATE_TRANSITION_FORBIDDEN");
        execute("UPDATE document.document_versions SET state='DRAFT' WHERE document_version_id=?", draft.id());
        execute("UPDATE document.content_revisions SET content_text=NULL, content_format=NULL WHERE document_version_id=?", draft.id());
        problem(patch(draft, creator, tag, body("Edit")), 409, "EDIT_SNAPSHOT_UNAVAILABLE");
        execute("UPDATE document.documents SET repository_connection_id=NULL WHERE document_id=?", creator.document());
        problem(patch(draft, creator, tag, body("Edit")), 503, "AUTHORIZATION_UNAVAILABLE");
        assertCounts(draft, 1, 0);
    }

    @Test
    void validatesContentEtagAndHttpTransport() throws Exception {
        var draft = createDraft();
        var creator = draft.creator();
        String tag = etag(read(draft, creator));
        problem(patch(draft, creator, null, body("Edit")), 428, "PRECONDITION_REQUIRED");
        problem(patch(draft, creator, "W/" + tag, body("Edit")), 400, "INVALID_IF_MATCH");
        problem(patch(draft, creator, VersionEtags.format(UUID.randomUUID(), 0), body("Edit")), 412, "REVISION_CONFLICT");
        for (String raw : List.of("{}", "{\"content\": 7}", "{\"content\": \"ok\", \"contentFormat\": \"TEXT\"}",
                "{\"content\": \"x\\u0000\"}", "{\"content\": \"x\\uD800\"}",
                body(" \n\u00a0"), body("€".repeat(87382)))) {
            problem(patch(draft, creator, tag, raw), 400, "INVALID_REQUEST");
        }
        var method = send("PUT", draft.path() + "/content", creator, body("Edit"), Map.of("If-Match", tag));
        problem(method, 405, "METHOD_NOT_ALLOWED");
        assertThat(method.headers().firstValue("Allow")).contains("PATCH");
        problem(send("PATCH", draft.path() + "/content", creator, body("Edit"), Map.of("Accept", "text/plain")),
                406, "NOT_ACCEPTABLE");
        problem(send("PATCH", draft.path() + "/content", creator, "Edit", Map.of("Content-Type", "text/plain")),
                415, "UNSUPPORTED_MEDIA_TYPE");
        assertCounts(draft, 1, 0);
        assertThat(code(patch(draft, creator, tag, body("€".repeat(87381) + "x")), 200)).isEqualTo(EDIT_ACTION);
    }

    @Test
    void concurrentEditsAndSubmitRespectOneVersionRevision() throws Exception {
        var draft = createDraft();
        var editor = authorFor(draft.creator());
        String tag = etag(read(draft, editor));
        var first = sendAsync(request("PATCH", draft.path() + "/content", editor, body("First"), Map.of("If-Match", tag)));
        var second = sendAsync(request("PATCH", draft.path() + "/content", draft.creator(), body("Second"), Map.of("If-Match", tag)));
        assertThat(List.of(first.get(15, TimeUnit.SECONDS).statusCode(), second.get(15, TimeUnit.SECONDS).statusCode()))
                .containsExactlyInAnyOrder(200, 412);
        assertCounts(draft, 2, 1);

        String latest = etag(read(draft, editor));
        var edit = sendAsync(request("PATCH", draft.path() + "/content", editor, body("Third"), Map.of("If-Match", latest)));
        var submit = sendAsync(request("POST", draft.path() + "/submit", editor, "{}",
                Map.of("If-Match", latest, "Idempotency-Key", "concurrent-submit")));
        assertThat(List.of(edit.get(15, TimeUnit.SECONDS).statusCode(), submit.get(15, TimeUnit.SECONDS).statusCode()))
                .containsExactlyInAnyOrder(200, 412);
        assertThat(data(read(draft, editor), 200).path("revision").asLong()).isEqualTo(2);
    }

    @Test
    void failedAuditRollsBackContentAndVersionRevision() throws Exception {
        var draft = createDraft();
        doThrow(new DataIntegrityViolationException("test audit failure"))
                .when(audits).saveAndFlush(argThat((DocumentAuditEntity row) -> EDIT_ACTION.equals(row.getAction())));
        problem(patch(draft, draft.creator(), etag(read(draft, draft.creator())), body("Edit")), 500, "PERSISTENCE_ERROR");
        var read = data(read(draft, draft.creator()), 200);
        assertThat(read.path("revision").asLong(-1)).isZero();
        assertThat(read.path("content").asString()).isEqualTo(INITIAL_CONTENT);
        assertCounts(draft, 1, 0);
    }

    @Test
    void yamlAndSpringdocDescribeTheSameRequestResponseAndProblems() throws Exception {
        var runtime = json.readTree(send("GET", "/v3/api-docs", fixture(), null, Map.of()).body());
        var options = new LoaderOptions();
        options.setMaxAliasesForCollections(1000);
        var spec = json.valueToTree(new Yaml(options).load(Files.readString(Path.of("../../contracts/openapi/s04-document.yaml"))));
        String path = "/paths/~1api~1v1~1document-versions~1{versionId}~1content/patch";
        var actual = runtime.at(path);
        var expected = spec.at(path);
        assertThat(actual.path("operationId")).isEqualTo(expected.path("operationId"));
        for (var contract : List.of(actual, expected)) {
            var ifMatch = contract.path("parameters").values().stream()
                    .filter(p -> "If-Match".equals(p.path("name").asString())).findFirst().orElseThrow();
            assertThat(ifMatch.path("required").asBoolean()).isTrue();
        }
        assertThat(actual.path("responses").propertyNames())
                .containsExactlyInAnyOrder("200", "400", "401", "403", "404", "405", "406", "409", "412", "415", "428", "500", "503")
                .containsExactlyInAnyOrderElementsOf(expected.path("responses").propertyNames());
        for (String status : actual.path("responses").propertyNames()) {
            String response = "/responses/" + status;
            assertThat(actual.at(response + "/headers").propertyNames())
                    .containsExactlyInAnyOrderElementsOf(expected.at(response + "/headers").propertyNames());
            String pointer = response + "/content/" + (status.equals("200") ? "application~1json" : "application~1problem+json") + "/schema";
            var actualSchema = resolve(runtime, actual.at(pointer));
            var expectedSchema = resolve(spec, expected.at(pointer));
            sameShape(actualSchema, expectedSchema);
            if (status.equals("200")) {
                sameShape(resolve(runtime, actualSchema.at("/properties/data")),
                        resolve(spec, expectedSchema.at("/properties/data")));
            } else {
                assertThat(actualSchema.at("/properties/code/enum"))
                        .isEqualTo(expectedSchema.at("/properties/code/enum"));
            }
        }
        String req = "/requestBody/content/application~1json/schema";
        var actualRequest = resolve(runtime, actual.at(req));
        sameShape(actualRequest, resolve(spec, expected.at(req)));
        assertThat(actualRequest.at("/properties/content/type").asString()).isEqualTo("string");
        assertThat(actualRequest.path("additionalProperties").asBoolean(true)).isFalse();
    }

    private Draft createDraft() throws Exception {
        var creator = fixture();
        grantAuthor(creator);
        String body = json.writeValueAsString(Map.of("content", INITIAL_CONTENT, "contentFormat", "TEXT",
                "targetKind", "TRACKED_BRANCH", "targetRef", "refs/heads/main", "sourceRelationship", "CODE_RELATED"));
        var response = send("POST", "/api/v1/documents/" + creator.document() + "/versions", creator,
                body, Map.of("Idempotency-Key", "draft"));
        return new Draft(creator, UUID.fromString(data(response, 201).path("versionId").asString()));
    }

    @Test void contentEditsAppendExactHashesAndKeepThePreviousRevisionAttribution() throws Exception {
        var draft = createDraft();
        var editor = authorFor(draft.creator());
        var original = data(read(draft, editor), 200);
        var changed = patch(draft, editor, etag(read(draft, editor)), body("hello"));
        data(changed, 200);
        var current = data(read(draft, editor), 200);
        assertThat(current.path("versionOrigin").asString()).isEqualTo("HUMAN_AUTHORED");
        assertThat(current.at("/contentProvenance/origin").asString()).isEqualTo("HUMAN_AUTHORED");
        assertThat(current.at("/contentProvenance/actorRef").asString()).isEqualTo(editor.actor().toString());
        assertThat(current.at("/contentProvenance/predecessorId"))
                .isEqualTo(original.at("/contentProvenance/revisionId"));
        assertThat(current.at("/contentProvenance/hashAlgorithm").asString()).isEqualTo("LD-CONTENT-v1/SHA-256");
        assertThat(current.at("/contentProvenance/contentHash").asString())
                .isEqualTo("8160ea49a71bd6afc22f616124b93fb3a7a79b474d43d6886044d07fb7743855");
        var history = data(send("GET", draft.path() + "/review-history", editor, null, Map.of()), 200).path("items");
        var content = history.values().stream().filter(row -> "CONTENT_REVISION".equals(row.path("origin").asString())).toList();
        assertThat(content).hasSize(2);
        assertThat(content.stream().map(row -> row.at("/contentProvenance/contentHash").asString()))
                .contains(original.at("/contentProvenance/contentHash").asString(), current.at("/contentProvenance/contentHash").asString());
    }

    @Test void humanEditPreservesAiAndUnlinkedExternalOriginHistory() throws Exception {
        for (String origin : List.of("AI_GENERATED", "EXTERNAL_GIT_IMPORT")) {
            var draft = createDraft();
            boolean ai = origin.equals("AI_GENERATED");
            String actor = ai ? "s05:execution:42" : "github:user:72";
            var evidence = ai ? Map.of("aiExecutionRef", actor, "provider", "fixture", "model", "fixture-model",
                    "modelVersion", "v1", "promptVersion", "p1", "configVersion", "c1")
                    : Map.of("sourceChangeRef", "s02:change:42", "repositoryConnectionId", draft.creator().repository().toString(),
                            "commitSha", SHA, "sourcePath", "docs/a.md", "blobSha", "b".repeat(40),
                            "externalActorRef", actor, "importerIdentityId", draft.creator().actor().toString());
            execute("UPDATE document.document_versions SET origin=? WHERE document_version_id=?", origin, draft.id());
            execute("UPDATE document.content_revisions SET origin=?,actor_kind=?,actor_ref=?,provenance_evidence=CAST(? AS jsonb),identity_verified=? WHERE document_version_id=?",
                    origin, ai ? "AI_EXECUTION" : "EXTERNAL_PRINCIPAL", actor, json.writeValueAsString(evidence), ai, draft.id());
            var editor = authorFor(draft.creator());
            var original = data(read(draft, editor), 200);
            data(patch(draft, editor, etag(read(draft, editor)), body("Human correction")), 200);
            var current = data(read(draft, editor), 200);
            assertThat(current.path("versionOrigin").asString()).isEqualTo(origin);
            assertThat(current.at("/contentProvenance/origin").asString()).isEqualTo("HUMAN_AUTHORED");
            var history = data(send("GET", draft.path() + "/review-history", editor, null, Map.of()), 200).path("items");
            var imported = history.values().stream().filter(row -> origin.equals(row.at("/contentProvenance/origin").asString())).findFirst().orElseThrow();
            assertThat(imported.at("/contentProvenance/actorRef").asString()).isEqualTo(actor);
            assertThat(imported.at("/contentProvenance/contentHash")).isEqualTo(original.at("/contentProvenance/contentHash"));
            assertThat(imported.at("/contentProvenance/identityVerified").asBoolean()).isEqualTo(ai);
        }
    }

    @Test void unverifiedProvenanceCannotEnterStaffReview() throws Exception {
        var draft = createDraft();
        execute("UPDATE document.content_revisions SET provenance_verified=false WHERE document_version_id=?", draft.id());
        var result = submit(draft, draft.creator(), etag(read(draft, draft.creator())), "unverified");
        assertThat(result.statusCode()).as(result.body()).isEqualTo(409);
        assertThat(json.readTree(result.body()).path("code").asString()).isEqualTo("PROVENANCE_INCOMPLETE");
        assertThat(data(read(draft, draft.creator()), 200).path("state").asString()).isEqualTo("DRAFT");
    }

    @Test void runtimeCannotRewriteVersionOriginOrPriorRevisionContent() throws Exception {
        var draft = createDraft();
        var detail = data(read(draft, draft.creator()), 200);
        UUID revision = UUID.fromString(detail.at("/contentProvenance/revisionId").asString());
        try (var connection = java.sql.DriverManager.getConnection(databaseUrl(), "ld_s04_app", runtimePassword())) {
            connection.setAutoCommit(false);
            try (var scope = connection.prepareStatement("SELECT set_config('app.tenant_id',?,true)")) {
                scope.setString(1, draft.creator().tenant().toString()); scope.execute();
            }
            try (var change = connection.prepareStatement("UPDATE document.document_versions SET origin='SYSTEM_GENERATED' WHERE document_version_id=?")) {
                change.setObject(1, draft.id());
                org.assertj.core.api.Assertions.assertThatThrownBy(change::executeUpdate).isInstanceOf(java.sql.SQLException.class);
            } finally { connection.rollback(); }
            try (var scope = connection.prepareStatement("SELECT set_config('app.tenant_id',?,true)")) {
                scope.setString(1, draft.creator().tenant().toString()); scope.execute();
            }
            try (var change = connection.prepareStatement("UPDATE document.content_revisions SET content_text='tampered' WHERE content_revision_id=?")) {
                change.setObject(1, revision);
                org.assertj.core.api.Assertions.assertThatThrownBy(change::executeUpdate).isInstanceOf(java.sql.SQLException.class);
            } finally { connection.rollback(); }
        }
        assertThat(data(read(draft, draft.creator()), 200)).isEqualTo(detail);
    }

    private static Fixture authorFor(Fixture owner) {
        var actor = newActor(owner);
        grantAuthor(actor);
        return actor;
    }

    private static Fixture newActor(Fixture owner) {
        return new Fixture(owner.tenant(), owner.workspace(), owner.repository(), owner.document(),
                owner.version(), owner.evidence(), UUID.randomUUID());
    }

    private static void grantAuthor(Fixture actor) {
        grant(actor, actor.tenant(), actor.workspace(), List.of("DEVELOPER"),
                List.of("WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_AUTHOR"), List.of(actor.repository()));
    }

    private HttpResponse<String> patch(Draft draft, Fixture actor, String tag, String body) throws Exception {
        return send("PATCH", draft.path() + "/content", actor, body, tag == null ? Map.of() : Map.of("If-Match", tag));
    }

    private HttpResponse<String> submit(Draft draft, Fixture actor, String tag, String key) throws Exception {
        return send("POST", draft.path() + "/submit", actor, "{}", Map.of("If-Match", tag, "Idempotency-Key", key));
    }

    private HttpResponse<String> read(Draft draft, Fixture actor) throws Exception {
        return send("GET", draft.path(), actor, null, Map.of());
    }

    private HttpResponse<String> send(String method, String path, Fixture actor, String body, Map<String, String> headers)
            throws Exception {
        return http.send(request(method, path, actor, body, headers), HttpResponse.BodyHandlers.ofString());
    }

    private java.util.concurrent.CompletableFuture<HttpResponse<String>> sendAsync(HttpRequest request) {
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest request(String method, String path, Fixture actor, String body, Map<String, String> headers)
            throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(12)).header("X-Correlation-ID", CORRELATION);
        if (actor != null) {
            builder.header("Authorization", "Bearer " + tokenFor(actor));
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        headers.forEach(builder::setHeader);
        return builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private String body(String content) {
        return json.writeValueAsString(Map.of("content", content));
    }

    private JsonNode data(HttpResponse<String> response, int status) {
        return parsed(response, status).path("data");
    }

    private String code(HttpResponse<String> response, int status) {
        return parsed(response, status).path("code").asString();
    }

    private JsonNode parsed(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        return json.readTree(response.body());
    }

    private void problem(HttpResponse<String> response, int status, String expectedCode) {
        assertThat(code(response, status)).isEqualTo(expectedCode);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
        assertThat(json.readTree(response.body()).path("correlationId").asString()).isEqualTo(CORRELATION);
    }

    private static String etag(HttpResponse<String> response) {
        return response.headers().firstValue("ETag").orElseThrow();
    }

    private static void assertCounts(Draft draft, long contentRevisions, long edits) throws Exception {
        assertThat(scalar("SELECT count(*) FROM document.content_revisions WHERE document_version_id=?", draft.id()))
                .isEqualTo(contentRevisions);
        assertThat(scalar("SELECT count(*) FROM document.document_audits WHERE document_version_id=? AND action=?",
                draft.id(), EDIT_ACTION)).isEqualTo(edits);
    }

    private static JsonNode resolve(JsonNode doc, JsonNode schema) {
        return schema.has("$ref") ? doc.at(schema.path("$ref").asString().substring(1)) : schema;
    }

    private static void sameShape(JsonNode actual, JsonNode expected) {
        assertThat(actual.path("properties").propertyNames())
                .containsExactlyInAnyOrderElementsOf(expected.path("properties").propertyNames());
        assertThat(actual.path("required").values()).containsExactlyInAnyOrderElementsOf(expected.path("required").values());
    }

    private record Draft(Fixture creator, UUID id) {
        String path() {
            return "/api/v1/document-versions/" + id;
        }
    }
}
