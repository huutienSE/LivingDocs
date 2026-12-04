package com.livingdocs.document;

import com.livingdocs.document.client.DocumentDraftSourceResolver;
import com.livingdocs.document.client.DocumentDraftSourceResolver.Scope;
import com.livingdocs.document.client.DocumentDraftSourceResolver.Selection;
import com.livingdocs.document.client.DocumentDraftSourceResolver.Snapshot;
import com.livingdocs.document.exception.DocumentDraftException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.mapper.DocumentReadMapper;
import com.livingdocs.document.model.DraftSourceTargetKind;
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
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import static com.livingdocs.document.ReviewApiIntegrationTest.*;
import static com.livingdocs.document.ReviewCommentsApiIntegrationTest.grant;
import static com.livingdocs.document.ReviewCommentsApiIntegrationTest.tokenFor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Real S04 HTTP and PostgreSQL with controlled S01 and test-only source resolution. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.import=", "springdoc.api-docs.enabled=true"})
class DocumentDraftApiIntegrationTest extends PostgresTestSupport {
    private static final String ORIGINAL_SHA = "a".repeat(40);
    private static final String NEW_SHA = "b".repeat(40);
    private static final String CONTENT = "  # Phạm vi\n\nNội dung bản nháp.  \n";
    private static final String BASE = "/api/v1/documents/";

    @LocalServerPort int port;
    @MockitoBean DocumentDraftSourceResolver source;
    @MockitoSpyBean DocumentReadMapper mapper;
    private final HttpClient http = HttpClient.newHttpClient();
    private final JsonMapper json = new JsonMapper();
    private final AtomicReference<String> head = new AtomicReference<>();

    @DynamicPropertySource
    static void submitAuthority(DynamicPropertyRegistry properties) {
        properties.add("livingdocs.submit.access-context-uri", ReviewAuthorityTestServer::uri);
        properties.add("livingdocs.submit.allow-insecure-http", () -> true);
    }

    @BeforeEach void configureSource() {
        head.set(ORIGINAL_SHA);
        when(source.resolve(any(), anyString())).thenAnswer(call -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return snapshot(call.getArgument(0), head.get());
        });
    }

    @Test void api100ThenDraftCanBeReadByApi101Api104Api106AndSubmittedByApi113() throws Exception {
        Fixture author = author();
        String token = tokenFor(author);
        Object collection = scalar("SELECT collection_id FROM document.documents WHERE document_id = ?", author.document());
        var document = data(send("POST", "/api/v1/workspaces/" + author.workspace() + "/documents", token,
                json.writeValueAsString(Map.of("title", "API 105 integration", "collectionId", collection,
                        "repositoryConnectionId", author.repository())),
                Map.of("Idempotency-Key", "document")), 201);
        UUID documentId = UUID.fromString(document.path("documentId").asString());
        var response = send("POST", BASE + documentId + "/versions", token, body().toString(),
                Map.of("Idempotency-Key", "draft"));
        var draft = data(response, 201);
        var versionId = UUID.fromString(draft.path("versionId").asString());
        String canonicalPath = "/api/v1/document-versions/" + versionId;
        assertThat(response.headers().firstValue("Location")).contains(canonicalPath);
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(draft.path("versionNo").asInt()).isEqualTo(1);
        assertThat(draft.path("state").asString()).isEqualTo("DRAFT");
        assertThat(draft.path("revision").asLong()).isZero();
        assertThat(draft.path("sourceSha").asString()).isEqualTo(ORIGINAL_SHA);
        verify(source).resolve(new Selection(new Scope(author.tenant(), author.workspace(), author.repository()),
                DraftSourceTargetKind.TRACKED_BRANCH, "refs/heads/main", null), "liv164-api105");

        assertThat(data(send("GET", BASE + documentId, token, null, Map.of()), 200)
                .path("latestVersionId").asString()).isEqualTo(versionId.toString());
        assertThat(data(send("GET", BASE + documentId + "/versions", token, null, Map.of()), 200)
                .path("items").get(0).path("versionId").asString()).isEqualTo(versionId.toString());
        var detailResponse = send("GET", canonicalPath, token, null, Map.of());
        var detail = data(detailResponse, 200);
        assertThat(detail.path("content").asString()).isEqualTo(CONTENT);
        assertThat(detail.path("contentFormat").asString()).isEqualTo("MARKDOWN");
        assertThat(detail.path("contentRevisionNo").asInt()).isEqualTo(1);
        for (String field : List.of("creatorActorRef", "initiatedByIdentityId", "editorIdentityId")) {
            assertThat(detail.path(field).asString()).isEqualTo(author.actor().toString());
        }
        assertThat(detail.path("templateVersionId").isNull()).isTrue();
        assertThat(detail.path("sourceConfigRevision").asString()).isEqualTo("fixture-config-1");
        assertThat(detail.path("sourceTargetRef").asString()).isEqualTo("refs/heads/main");
        assertThat(detail.path("sourceComparisonSha").isNull()).isTrue();
        assertThat(detail.path("sourceCapturedAt").asString()).isNotBlank();
        assertThat(scalar("SELECT evidence_type FROM document.document_evidence_refs WHERE document_version_id = ?", versionId))
                .isEqualTo("MANUAL_DRAFT_CODE_COMMIT");
        assertThat(scalar("SELECT source_ref FROM document.document_evidence_refs WHERE document_version_id = ?", versionId))
                .isEqualTo("urn:livingdocs:s04:repository-connection:" + author.repository()
                        + ":source:TRACKED_BRANCH:refs%2Fheads%2Fmain:commit:" + ORIGINAL_SHA);
        assertThat(scalar("SELECT action FROM document.document_audits WHERE document_version_id = ?", versionId))
                .isEqualTo("DOCUMENT_DRAFT_CREATED");

        head.set(NEW_SHA);
        var evidence = data(send("GET", canonicalPath + "/evidence", token, null, Map.of()), 200);
        assertThat(evidence.path("sourceBinding").path("headSha").asString()).isEqualTo(ORIGINAL_SHA);
        assertThat(evidence.path("sourceBinding").path("repositoryConnectionId").asString())
                .isEqualTo(author.repository().toString());
        assertThat(evidence.path("sourceBinding").path("comparisonSha").isNull()).isTrue();
        assertThat(evidence.path("evidence").size()).isEqualTo(1);
        var entry = evidence.path("evidence").get(0);
        assertThat(entry.path("kind").asString()).isEqualTo("MANUAL_DRAFT_CODE_COMMIT");
        assertThat(entry.path("sourceRef").asString()).endsWith(":commit:" + ORIGINAL_SHA);
        assertThat(entry.path("artifactRef").isNull()).isTrue();
        assertThat(entry.propertyNames()).containsExactlyInAnyOrder("ref", "kind", "sourceRef", "artifactRef", "attachedAt");
        String etag = detailResponse.headers().firstValue("ETag").orElseThrow();
        var submitted = data(send("POST", canonicalPath + "/submit", token, "{}",
                Map.of("Idempotency-Key", "submit", "If-Match", etag)), 200);
        assertThat(submitted.path("state").asString()).isEqualTo("IN_REVIEW");
        assertThat(submitted.path("sourceBinding").path("headSha").asString()).isEqualTo(ORIGINAL_SHA);
        var replay = send("POST", BASE + documentId + "/versions", token, body().toString(),
                Map.of("Idempotency-Key", "draft"));
        assertThat(data(replay, 201)).isEqualTo(draft);
        verifyNoMoreInteractions(source);
    }

    @Test void commitsIndependentDraftWithScopedTemplateAndReplaysCanonicalPayload() throws Exception {
        var author = author();
        var template = templateVersion(author.tenant(), "WORKSPACE", author.workspace());
        var request = body().put("contentFormat", "TEXT").put("targetKind", "PR").put("targetRef", "17")
                .put("sourceRelationship", "INDEPENDENT").put("explicitSha", ORIGINAL_SHA.toUpperCase(java.util.Locale.ROOT))
                .put("templateVersionId", template.toString());
        var result = data(create(author, "pr", request), 201);
        var versionId = UUID.fromString(result.path("versionId").asString());
        assertThat(result.path("versionNo").asInt()).isEqualTo(2);
        assertThat(scalar("SELECT evidence_type FROM document.document_evidence_refs WHERE document_version_id = ?", versionId))
                .isEqualTo("MANUAL_DRAFT_REPOSITORY_CONTEXT");
        var detail = data(send("GET", "/api/v1/document-versions/" + versionId, tokenFor(author), null, Map.of()), 200);
        assertThat(detail.path("contentFormat").asString()).isEqualTo("TEXT");
        assertThat(detail.path("templateVersionId").asString()).isEqualTo(template.toString());
        assertThat(detail.path("sourceTargetKind").asString()).isEqualTo("PR");
        var evidence = data(send("GET", "/api/v1/document-versions/" + versionId + "/evidence",
                tokenFor(author), null, Map.of()), 200);
        assertThat(evidence.path("sourceBinding").path("targetRef").asString()).isEqualTo("17");
        assertThat(evidence.path("evidence").get(0).path("kind").asString())
                .isEqualTo("MANUAL_DRAFT_REPOSITORY_CONTEXT");
        assertThat(data(create(author, "pr", request.put("explicitSha", ORIGINAL_SHA)), 201)).isEqualTo(result);
        problem(create(author, "pr", request.put("content", "Changed")), 409, "IDEMPOTENCY_CONFLICT");
        verify(source, times(1)).resolve(any(), anyString());
    }

    @Test void enforcesReadScopeAndFreshPermissionBeforeResolveAndReplay() throws Exception {
        var author = author();
        var outsider = author();
        String url = BASE + author.document() + "/versions";
        problem(send("POST", url, null, body().toString(), Map.of("Idempotency-Key", "draft")), 401, "UNAUTHENTICATED");
        problem(send("POST", url, tokenFor(outsider), body().toString(), Map.of("Idempotency-Key", "draft")),
                404, "DOCUMENT_NOT_FOUND");
        grant(author, author.tenant(), author.workspace(), List.of("DEVELOPER"), List.of("WORKSPACE_VIEW"),
                List.of(author.repository()));
        problem(create(author, "draft", body()), 404, "DOCUMENT_NOT_FOUND");
        grant(author, author.tenant(), author.workspace(), List.of("STAFF"), List.of("WORKSPACE_VIEW", "DOCUMENT_READ"),
                List.of(author.repository()));
        problem(create(author, "draft", body()), 403, "REVIEW_FORBIDDEN");
        grantAuthor(author);
        ReviewAuthorityTestServer.FRESH_DECISIONS.put(author.actor(), "DENY");
        problem(create(author, "draft", body()), 403, "REVIEW_FORBIDDEN");
        ReviewAuthorityTestServer.FRESH_DECISIONS.remove(author.actor());
        verifyNoInteractions(source);

        data(create(author, "draft", body()), 201);
        ReviewAuthorityTestServer.FRESH_STATUSES.put(author.actor(), 503);
        try {
            problem(create(author, "draft", body()), 503, "AUTHORIZATION_UNAVAILABLE");
        } finally {
            ReviewAuthorityTestServer.FRESH_STATUSES.remove(author.actor());
        }
        verify(source, times(1)).resolve(any(), anyString());
    }

    @Test void sourceErrorsAndScopeDriftLeaveNoDraftOrReceiptAndAllowRetry() throws Exception {
        var author = author();
        problem(create(author, "retry", body().put("explicitSha", NEW_SHA)), 409, "STALE_SHA");
        doThrow(new DocumentDraftException(ReviewErrorCode.SOURCE_TARGET_NOT_FOUND, "Source target not found."))
                .when(source).resolve(any(), anyString());
        problem(create(author, "retry", body()), 404, "SOURCE_TARGET_NOT_FOUND");
        doThrow(DocumentDraftException.sourceUnavailable()).when(source).resolve(any(), anyString());
        problem(create(author, "retry", body()), 503, "SOURCE_RESOLVE_UNAVAILABLE");
        doAnswer(call -> {
            Selection selection = call.getArgument(0);
            return snapshot(new Selection(new Scope(author.tenant(), author.workspace(), UUID.randomUUID()),
                    selection.targetKind(), selection.targetRef(), null), ORIGINAL_SHA);
        }).when(source).resolve(any(), anyString());
        problem(create(author, "retry", body()), 503, "SOURCE_RESOLVE_UNAVAILABLE");
        assertEmptyDraft(author);

        doAnswer(call -> {
            execute("UPDATE document.documents SET repository_connection_id = ? WHERE document_id = ?",
                    UUID.randomUUID(), author.document());
            return snapshot(call.getArgument(0), ORIGINAL_SHA);
        }).when(source).resolve(any(), anyString());
        problem(create(author, "retry", body()), 404, "DOCUMENT_NOT_FOUND");
        assertEmptyDraft(author);
        execute("UPDATE document.documents SET repository_connection_id = ? WHERE document_id = ?",
                author.repository(), author.document());
        doAnswer(call -> snapshot(call.getArgument(0), ORIGINAL_SHA)).when(source).resolve(any(), anyString());
        data(create(author, "retry", body()), 201);
    }

    @Test void rejectsUnknownFieldsWrongTemplateScopeAndInvalidInputs() throws Exception {
        var author = author();
        var foreign = templateVersion(author.tenant(), "WORKSPACE", UUID.randomUUID());
        problem(create(author, "test", body().put("templateVersionId", foreign.toString())), 404, "TEMPLATE_VERSION_NOT_FOUND");
        for (var invalid : List.of(body().put("content", " \n\u00a0"), body().put("content", 42),
                body().put("content", "€".repeat(87382)), body().put("targetRef", "refs/heads/../x"),
                body().put("targetKind", "PR").put("targetRef", "2147483648"),
                body().put("explicitSha", "0".repeat(40)), body().put("repositoryConnectionId", UUID.randomUUID().toString()),
                body().putNull("sourceRelationship"))) {
            problem(create(author, "test", invalid), 400, "INVALID_REQUEST");
        }
        problem(create(author, "invalid key", body()), 400, "INVALID_REQUEST");
        problem(send("POST", BASE + author.document() + "/versions", tokenFor(author), body().toString(), Map.of()),
                400, "INVALID_REQUEST");
        verifyNoInteractions(source);
        data(create(author, "max", body().put("content", "€".repeat(87381) + "x")), 201);
    }

    @Test void concurrentRequestsReuseOneReceiptAndAllocateDifferentVersionNumbersForDifferentKeys() throws Exception {
        var author = author();
        String token = tokenFor(author);
        String path = BASE + author.document() + "/versions";
        var barrier = new CyclicBarrier(2);
        doAnswer(call -> {
            barrier.await(8, TimeUnit.SECONDS);
            return snapshot(call.getArgument(0), ORIGINAL_SHA);
        }).when(source).resolve(any(), anyString());
        var first = http.sendAsync(request("POST", path, token, body().toString(), Map.of("Idempotency-Key", "same")),
                HttpResponse.BodyHandlers.ofString());
        var second = http.sendAsync(request("POST", path, token, body().toString(), Map.of("Idempotency-Key", "same")),
                HttpResponse.BodyHandlers.ofString());
        assertThat(data(first.get(15, TimeUnit.SECONDS), 201)).isEqualTo(data(second.get(15, TimeUnit.SECONDS), 201));
        assertThat(scalar("SELECT count(*) FROM document.document_draft_receipts WHERE document_id = ?", author.document()))
                .isEqualTo(1L);

        var third = http.sendAsync(request("POST", path, token, body().toString(), Map.of("Idempotency-Key", "left")),
                HttpResponse.BodyHandlers.ofString());
        var fourth = http.sendAsync(request("POST", path, token, body().toString(), Map.of("Idempotency-Key", "right")),
                HttpResponse.BodyHandlers.ofString());
        assertThat(List.of(data(third.get(15, TimeUnit.SECONDS), 201).path("versionNo").asInt(),
                data(fourth.get(15, TimeUnit.SECONDS), 201).path("versionNo").asInt())).containsExactlyInAnyOrder(3, 4);
    }

    @Test void failureAfterVersionInsertRollsBackDraftAndDependentRows() throws Exception {
        var author = author();
        doThrow(new DataIntegrityViolationException("Test failure")).when(mapper).draftCreated(any());
        problem(create(author, "retry", body()), 500, "PERSISTENCE_ERROR");
        assertEmptyDraft(author);
        for (String table : List.of("content_revisions", "document_evidence_refs", "document_audits")) {
            long baseline = table.equals("document_audits") ? 0L : 1L;
            assertThat(scalar("SELECT count(*) FROM document." + table + " WHERE tenant_id = ?", author.tenant()))
                    .isEqualTo(baseline);
        }
        doCallRealMethod().when(mapper).draftCreated(any());
        assertThat(data(create(author, "retry", body()), 201).path("versionNo").asInt()).isEqualTo(2);
    }

    @Test void staticAndRuntimeContractAgreeOnRequestResponseAndErrors() throws Exception {
        var runtime = json.readTree(send("GET", "/v3/api-docs", tokenFor(author()), null, Map.of()).body());
        var options = new LoaderOptions();
        options.setMaxAliasesForCollections(1000);
        var yaml = Files.readString(Path.of("../../contracts/openapi/s04-document.yaml"));
        var spec = json.valueToTree(new Yaml(options).load(yaml));
        String path = "/paths/~1api~1v1~1documents~1{documentId}~1versions/post";
        var staticOperation = spec.at(path);
        var runtimeOperation = runtime.at(path);
        assertThat(runtimeOperation.path("operationId")).isEqualTo(staticOperation.path("operationId"));
        assertThat(runtimeOperation.path("responses").propertyNames())
                .containsExactlyInAnyOrderElementsOf(staticOperation.path("responses").propertyNames());
        for (String status : staticOperation.path("responses").propertyNames()) {
            assertThat(runtimeOperation.at("/responses/" + status + "/headers").propertyNames())
                    .containsExactlyInAnyOrderElementsOf(staticOperation.at("/responses/" + status + "/headers").propertyNames());
        }
        var statRequest = schema(spec, staticOperation.at("/requestBody/content/application~1json/schema"));
        var runRequest = schema(runtime, runtimeOperation.at("/requestBody/content/application~1json/schema"));
        assertShape(statRequest, runRequest);
        assertThat(runRequest.path("additionalProperties").asBoolean(true)).isFalse();
        var statResponse = schema(spec, staticOperation.at("/responses/201/content/application~1json/schema"));
        var runResponse = schema(runtime, runtimeOperation.at("/responses/201/content/application~1json/schema"));
        assertShape(statResponse, runResponse);
        assertShape(schema(spec, statResponse.at("/properties/data")), schema(runtime, runResponse.at("/properties/data")));
        var statError = schema(spec, staticOperation.at("/responses/503/content/application~1problem+json/schema"));
        var runError = schema(runtime, runtimeOperation.at("/responses/503/content/application~1problem+json/schema"));
        assertShape(statError, runError);
        assertThat(runError.at("/properties/code/enum")).isEqualTo(statError.at("/properties/code/enum"));
    }

    private static void assertShape(JsonNode expected, JsonNode actual) {
        assertThat(actual.path("properties").propertyNames()).containsExactlyInAnyOrderElementsOf(expected.path("properties").propertyNames());
        assertThat(actual.path("required").values()).containsExactlyInAnyOrderElementsOf(expected.path("required").values());
    }

    private static JsonNode schema(JsonNode document, JsonNode pointer) {
        return document.at(pointer.path("$ref").asString().substring(1));
    }

    private static Snapshot snapshot(Selection selection, String sha) {
        return new Snapshot(selection.scope(), selection.targetKind(), selection.targetRef(), sha, "fixture-config-1");
    }

    private static Fixture author() throws Exception {
        Fixture fixture = fixture();
        grantAuthor(fixture);
        return fixture;
    }

    private static void grantAuthor(Fixture fixture) {
        grant(fixture, fixture.tenant(), fixture.workspace(), List.of("DEVELOPER"),
                List.of("WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_AUTHOR"), List.of(fixture.repository()));
    }

    private static UUID templateVersion(UUID tenant, String type, UUID scope) throws Exception {
        UUID template = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        execute("INSERT INTO document.document_templates(template_id,tenant_id,scope_type,scope_ref,name,document_type) "
                + "VALUES (?,?,?,?,'Design','Design')", template, tenant, type, scope);
        execute("INSERT INTO document.template_versions(template_version_id,tenant_id,template_id,version_no,structure_ref) "
                + "VALUES (?,?,?,1,'test://structure')", version, tenant, template);
        return version;
    }

    private static void assertEmptyDraft(Fixture author) throws Exception {
        assertThat(scalar("SELECT count(*) FROM document.document_versions WHERE document_id = ?", author.document()))
                .isEqualTo(1L);
        assertThat(scalar("SELECT count(*) FROM document.document_draft_receipts WHERE document_id = ?", author.document()))
                .isEqualTo(0L);
    }

    private ObjectNode body() {
        return json.createObjectNode().put("content", CONTENT).put("targetKind", "TRACKED_BRANCH")
                .put("targetRef", "refs/heads/main").put("sourceRelationship", "CODE_RELATED");
    }

    private HttpResponse<String> create(Fixture author, String key, ObjectNode body) throws Exception {
        return send("POST", BASE + author.document() + "/versions", tokenFor(author), body.toString(), Map.of("Idempotency-Key", key));
    }

    private HttpRequest request(String method, String path, String token, String body, Map<String, String> headers) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(15)).header("X-Correlation-ID", "liv164-api105");
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json");
        headers.forEach(request::header);
        return request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private HttpResponse<String> send(String method, String path, String token, String body, Map<String, String> headers)
            throws Exception {
        return http.send(request(method, path, token, body, headers), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode data(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        return json.readTree(response.body()).path("data");
    }

    private void problem(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
        var problem = json.readTree(response.body());
        assertThat(problem.path("code").asString()).isEqualTo(code);
        assertThat(problem.path("correlationId").asString()).isEqualTo("liv164-api105");
    }
}
