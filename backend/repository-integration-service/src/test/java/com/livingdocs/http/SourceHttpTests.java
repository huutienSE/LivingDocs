package com.livingdocs.http;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.livingdocs.client.GitHubInstallationTokenProvider;
import com.livingdocs.client.GitHubInstallationTokenProvider.RepositoryAccess;
import com.livingdocs.client.GitHubSourceClient;
import com.livingdocs.client.GitHubSourceClient.CommitObservation;
import com.livingdocs.entity.GithubConnectionEntity;
import com.livingdocs.exception.SourceApiException;
import com.livingdocs.exception.SourceApiException.UnavailableReason;
import com.livingdocs.entity.RepositoryConnectionEntity;
import com.livingdocs.entity.TrackedBranchEntity;
import com.livingdocs.model.SourceScope;
import com.livingdocs.service.SourceResolveService;
import com.livingdocs.security.SourceServiceAuthentication;
import com.livingdocs.security.SourceServiceIdentityMapper;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import jakarta.persistence.EntityManager;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.core.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.flywaydb.core.Flyway;
import tools.jackson.databind.json.JsonMapper;

/** HTTP thật; PostgreSQL test riêng, không dùng DB hoặc GitHub của người dùng. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"livingdocs.source.lookup.github-ready-statuses=CONNECTED", "livingdocs.source.http.allow-insecure-transport=true"})
@ActiveProfiles("db")
@EnabledIfEnvironmentVariable(named = "DB_URL", matches = "jdbc:postgresql:.*")
class SourceHttpTests {
    @LocalServerPort
    private int port;
    private static final String A = "a".repeat(40);
    private static final String ISSUER = "urn:livingdocs:liv122-test-only";
    private static final KeyPair KEY = keyPair();
    @Autowired private EntityManager entities;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private Flyway flyway;
    @Autowired private JsonMapper json;
    @MockitoBean private GitHubInstallationTokenProvider tokens;
    @MockitoBean private GitHubSourceClient github;
    @MockitoSpyBean private SourceResolveService resolver;
    @TestBean(name = "sourceServiceJwtDecoder", methodName = "testJwtDecoder") private JwtDecoder decoder;
    @TestBean(name = "sourceServiceIdentity", methodName = "testIdentities") private SourceServiceIdentityMapper identities;
    private final List<UUID> tenants = new ArrayList<>();

    @Test
    void missingServiceIdentityIsRejectedBeforeParsingTheRequest() throws Exception {
        var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/internal/v1/source/validate"))
                .header("Content-Type", "application/json")
                .header("X-Correlation-ID", "liv122-http-test")
                .POST(HttpRequest.BodyPublishers.ofString("invalid-json")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, response.statusCode());
        assertEquals("Bearer", response.headers().firstValue("WWW-Authenticate").orElseThrow());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        assertEquals("liv122-http-test", response.headers().firstValue("X-Correlation-ID").orElseThrow());
        assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("application/problem+json"));
        assertTrue(response.body().contains("\"code\":\"INVALID_SERVICE_IDENTITY\""));
    }

    @Test
    void callerCanResolveAndValidateTheSameSourceThroughHttp() throws Exception {
        UUID[] fixture = fixture();
        String token = token(fixture, List.of("source:resolve", "source:validate"));
        var resolved = send("resolve", body(fixture[2], null), token);
        assertEquals(200, resolved.statusCode(), resolved.body());
        var snapshot = json.readTree(resolved.body());
        assertEquals("SOURCE_RESOLVED", snapshot.path("code").asString());
        assertEquals(A, snapshot.at("/data/resolvedSha").asString());
        assertEquals("TRACKED_BRANCH", snapshot.at("/data/targetKind").asString());
        assertEquals(fixture[0].toString(), snapshot.at("/data/tenantId").asString());
        var validated = send("validate", body(fixture[2], snapshot.at("/data/configRevision").asString()), token);
        assertEquals(200, validated.statusCode(), validated.body());
        var receipt = json.readTree(validated.body());
        assertEquals("SOURCE_VALIDATED", receipt.path("code").asString());
        assertEquals("PASS", receipt.at("/data/validationStatus").asString());
        assertEquals("CURRENT", receipt.at("/data/reason").asString());
        assertEquals(A, receipt.at("/data/validatedHeadSha").asString());
        assertEquals("1", receipt.at("/data/sourceRevision").asString());
        assertNotNull(UUID.fromString(receipt.at("/data/validationId").asString()));
        assertTrue(Instant.parse(receipt.at("/data/expiresAt").asString())
                .isAfter(Instant.parse(receipt.at("/data/checkedAt").asString())));
        assertFalse(validated.body().contains("credential"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsOversizedBodiesIncludingChunkedRequests(boolean chunked) throws Exception {
        UUID[] scope = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        byte[] payload = (" ".repeat(16_384) + body(scope[2], null)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var publisher = chunked ? HttpRequest.BodyPublishers.ofInputStream(() -> new java.io.ByteArrayInputStream(payload))
                : HttpRequest.BodyPublishers.ofByteArray(payload);
        var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/internal/v1/source/resolve"))
                .header("Authorization", "Bearer " + token(scope, List.of("source:resolve")))
                .header("Content-Type", "application/json").POST(publisher).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(413, response.statusCode(), response.body());
        assertEquals("PAYLOAD_TOO_LARGE", json.readTree(response.body()).path("code").asString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"duplicate", "unknown", "number", "trailing", "null", "enum", "uuid", "zero-sha", "ref"})
    void rejectsRequestsThatDoNotMatchTheWireContract(String invalid) throws Exception {
        UUID[] scope = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        String valid = body(scope[2], null);
        String payload = switch (invalid) {
            case "duplicate" -> valid.replace("\"targetKind\":", "\"targetKind\":\"PR\",\"targetKind\":");
            case "unknown" -> valid.replace("}", ",\"tenantId\":\"" + scope[0] + "\"}");
            case "number" -> valid.replace("\"refs/heads/main\"", "123");
            case "trailing" -> valid + " {}";
            case "null" -> valid.replace("\"refs/heads/main\"", "null");
            case "enum" -> valid.replace("TRACKED_BRANCH", "BRANCH");
            case "uuid" -> valid.replace(scope[2].toString(), "1-1-1-1-1");
            case "zero-sha" -> valid.replace("}", ",\"explicitSha\":\"" + "0".repeat(40) + "\"}");
            case "ref" -> valid.replace("refs/heads/main", "refs/heads/../main");
            default -> throw new IllegalArgumentException();
        };
        var response = send("resolve", payload, token(scope, List.of("source:resolve")));
        assertEquals(400, response.statusCode(), invalid + ": " + response.body());
        assertEquals("INVALID_REQUEST", json.readTree(response.body()).path("code").asString());
    }

    @Test
    void operationPermissionIsCheckedBeforeJsonAndResourceScopeBeforeLookup() throws Exception {
        UUID[] scope = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        var deniedAction = send("validate", "invalid-json", token(scope, List.of("source:resolve")));
        assertEquals(403, deniedAction.statusCode());
        assertEquals("FORBIDDEN_SCOPE", json.readTree(deniedAction.body()).path("code").asString());
        var deniedResource = send("resolve", body(UUID.randomUUID(), null), token(scope, List.of("source:resolve")));
        assertEquals(403, deniedResource.statusCode());
        assertEquals("FORBIDDEN_SCOPE", json.readTree(deniedResource.body()).path("code").asString());
        verifyNoInteractions(tokens, github);
    }

    @ParameterizedTest
    @ValueSource(strings = {"expired", "issuer", "audience", "signature", "user", "workload"})
    void invalidServiceIdentitiesAreRejected(String invalid) throws Exception {
        UUID[] scope = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        String bearer = token(scope, List.of("source:resolve"), builder -> {
            switch (invalid) {
                case "expired" -> builder.expirationTime(Date.from(Instant.now().minusSeconds(120)));
                case "issuer" -> builder.issuer("urn:untrusted");
                case "audience" -> builder.audience("another-service");
                case "user" -> builder.claim("test_identity", "user");
                case "workload" -> builder.subject("untrusted-workload");
                default -> { }
            }
        });
        if (invalid.equals("signature")) {
            int start = bearer.lastIndexOf('.') + 1;
            bearer = bearer.substring(0, start) + (bearer.charAt(start) == 'A' ? 'B' : 'A') + bearer.substring(start + 1);
        }
        var response = send("resolve", body(scope[2], null), bearer);
        assertEquals(401, response.statusCode(), invalid + ": " + response.body());
        assertEquals("INVALID_SERVICE_IDENTITY", json.readTree(response.body()).path("code").asString());
        assertEquals("Bearer", response.headers().firstValue("WWW-Authenticate").orElseThrow());
        verifyNoInteractions(tokens, github);
    }

    @Test
    void wrongTenantOrWorkspaceDoesNotRevealTheConnection() throws Exception {
        UUID[] actual = fixture();
        for (UUID[] wrong : List.of(new UUID[]{UUID.randomUUID(), actual[1], actual[2]},
                new UUID[]{actual[0], UUID.randomUUID(), actual[2]})) {
            var response = send("resolve", body(actual[2], null), token(wrong, List.of("source:resolve")));
            assertEquals(404, response.statusCode(), response.body());
            assertEquals("UNKNOWN_CONNECTION", json.readTree(response.body()).path("code").asString());
        }
        verifyNoInteractions(github);
    }

    @Test
    void staleConfigurationAndShaAndUnavailableProviderHaveDistinctErrors() throws Exception {
        UUID[] scope = fixture();
        String bearer = token(scope, List.of("source:resolve", "source:validate"));
        var resolved = send("resolve", body(scope[2], null), bearer);
        assertEquals(200, resolved.statusCode(), resolved.body());
        String config = json.readTree(resolved.body()).at("/data/configRevision").asString();
        assertProblem(send("validate", body(scope[2], "v1:0:0"), bearer), 409, "CONFIG_CHANGED");
        assertProblem(send("validate", body(scope[2], config).replace(A, "b".repeat(40)), bearer), 409, "STALE_SHA");
        when(github.readBranch(any(), anyString())).thenThrow(SourceApiException.unavailable(UnavailableReason.GITHUB_RESPONSE_TOO_LARGE));
        var unavailable = send("resolve", body(scope[2], null), bearer);
        assertProblem(unavailable, 503, "SOURCE_UNAVAILABLE");
        assertEquals("Source cannot currently be verified", json.readTree(unavailable.body()).path("detail").asString());
        assertFalse(unavailable.body().contains("GitHub response exceeds the maximum allowed size"));
        doThrow(new IllegalStateException("SECRET-INTERNAL-DETAIL")).when(github).readBranch(any(), anyString());
        var internal = send("resolve", body(scope[2], null), bearer);
        assertProblem(internal, 500, "INTERNAL_ERROR");
        assertFalse(internal.body().contains("SECRET-INTERNAL-DETAIL"));
    }

    @Test
    void unexpectedFailureBeforeMvcUsesTheSameProblemContract() throws Exception {
        UUID[] scope = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        String bearer = token(scope, List.of("source:resolve"), builder ->
                builder.claim("test_reject_with_internal_failure", true));

        var response = send("resolve", body(scope[2], null), bearer);

        assertProblem(response, 500, "INTERNAL_ERROR");
        assertEquals("Source operation could not be completed", json.readTree(response.body()).path("detail").asString());
        assertFalse(response.body().contains("TEST-AUTH-ADAPTER-FAILURE"));
        verifyNoInteractions(tokens, github);
    }

    @Test
    void methodAndMediaTypeFailuresUseProblemDetails() throws Exception {
        UUID[] scope = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        String bearer = token(scope, List.of("source:resolve"));
        var method = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/internal/v1/source/resolve"))
                .header("Authorization", "Bearer " + bearer).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertProblem(method, 405, "METHOD_NOT_ALLOWED");
        assertEquals("POST", method.headers().firstValue("Allow").orElseThrow());
        var media = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/internal/v1/source/resolve"))
                .header("Authorization", "Bearer " + bearer).header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString(body(scope[2], null))).build(), HttpResponse.BodyHandlers.ofString());
        assertProblem(media, 415, "UNSUPPORTED_MEDIA_TYPE");
    }

    @Test
    void runtimeOpenApiMatchesThePublishedSourceHttpContract() throws Exception {
        UUID[] scope = {UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()};
        var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v3/api-docs"))
                .header("Authorization", "Bearer " + token(scope, List.of("source:resolve"))).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        var runtime = json.readTree(response.body());
        var root = java.nio.file.Path.of("").toAbsolutePath();
        while (root != null && !java.nio.file.Files.exists(root.resolve("contracts/openapi/s02-repository.yaml"))) root = root.getParent();
        assertNotNull(root, "Repository contract must be available for conformance test");
        java.nio.file.Files.writeString(root.resolve("backend/repository-integration-service/target/liv122-http-runtime-openapi.json"), response.body());
        var yamlOptions = new org.yaml.snakeyaml.LoaderOptions();
        yamlOptions.setMaxAliasesForCollections(1000); // Trusted repository spec reuses its shared Problem response.
        var declared = json.valueToTree(new org.yaml.snakeyaml.Yaml(yamlOptions).load(
                java.nio.file.Files.readString(root.resolve("contracts/openapi/s02-repository.yaml"))));
        for (String operation : List.of("resolve", "validate")) {
            String path = "/internal/v1/source/" + operation;
            var actual = runtime.path("paths").path(path).path("post");
            var expected = declared.path("paths").path(path).path("post");
            assertEquals(expected.path("operationId"), actual.path("operationId"));
            assertEquals(expected.path("requestBody").path("required"), actual.path("requestBody").path("required"));
            var actualExample = actual.path("requestBody").path("content").path("application/json").path("example");
            if (actualExample.isTextual()) actualExample = json.readTree(actualExample.asString());
            assertEquals(expected.path("requestBody").path("content").path("application/json").path("example"),
                    actualExample, operation + ": request example");
            assertEquals(expected.path("security"), actual.path("security"));
            for (String code : List.of("200", "400", "401", "403", "404", "405", "406", "409", "413", "415", "500", "503")) {
                assertEquals(expected.path("responses").path(code).path("content"), actual.path("responses").path(code).path("content"), operation + ": " + code);
                assertEquals(expected.path("responses").path(code).path("headers"), actual.path("responses").path(code).path("headers"), operation + ": headers " + code);
            }
        }
        var contentOperation = runtime.path("paths").path("/internal/v1/source/content").path("post");
        var declaredContent = declared.path("paths").path("/internal/v1/source/content").path("post");
        assertEquals(declaredContent.path("operationId"), contentOperation.path("operationId"));
        var contentExample = contentOperation.path("requestBody").path("content").path("application/json").path("example");
        if (contentExample.isTextual()) contentExample = json.readTree(contentExample.asString());
        assertEquals(declaredContent.path("requestBody").path("content").path("application/json").path("example"),
                contentExample, "content: request example");
        for (String name : List.of("SourceResolveRequest", "SourceValidationRequest", "SourceSnapshotView", "SourceValidationReceipt",
                "SuccessResponseSourceSnapshotView", "SuccessResponseSourceValidationReceipt", "Problem")) {
            var actual = runtime.path("components").path("schemas").path(name);
            var expected = declared.path("components").path("schemas").path(name);
            var actualFields = new TreeSet<String>(); actual.path("properties").propertyNames().forEach(actualFields::add);
            var expectedFields = new TreeSet<String>(); expected.path("properties").propertyNames().forEach(expectedFields::add);
            assertEquals(expectedFields, actualFields, name + ": fields");
            var actualRequired = new TreeSet<String>(); actual.path("required").forEach(value -> actualRequired.add(value.asString()));
            var expectedRequired = new TreeSet<String>(); expected.path("required").forEach(value -> expectedRequired.add(value.asString()));
            assertEquals(expectedRequired, actualRequired, name + ": required");
            if (name.equals("SourceSnapshotView") || name.equals("SourceValidationReceipt")) {
                for (String property : expectedFields) {
                    for (String constraint : List.of("pattern", "minLength", "maxLength")) {
                        assertEquals(expected.path("properties").path(property).path(constraint),
                                actual.path("properties").path(property).path(constraint),
                                name + "." + property + ": " + constraint);
                    }
                }
            }
        }
    }

    private void assertProblem(HttpResponse<String> response, int status, String code) {
        assertEquals(status, response.statusCode(), response.body());
        var problem = json.readTree(response.body());
        assertEquals(code, problem.path("code").asString());
        assertEquals(status, problem.path("status").asInt());
        assertTrue(problem.path("instance").asString().startsWith("urn:uuid:"));
        assertEquals(response.headers().firstValue("X-Correlation-ID").orElseThrow(), problem.path("correlationId").asString());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("application/problem+json"));
    }

    private HttpResponse<String> send(String operation, String body, String token) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/internal/v1/source/" + operation))
                .header("Content-Type", "application/json").header("Authorization", "Bearer " + token)
                .header("X-Correlation-ID", "liv122-http-test")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void snapshotLifecyclePreservesDuplicateGenerationAndExposesAbsenceAndRecreation() throws Exception {
        UUID[] f = fixture();
        String bearer = token(f, List.of("source:resolve"));
        var first = json.readTree(send("resolve", body(f[2], null), bearer).body()).path("data");
        assertEquals("PRESENT", first.path("targetState").asString());
        assertEquals(1, first.path("targetGeneration").asLong());
        var duplicate = json.readTree(send("resolve", body(f[2], null), bearer).body()).path("data");
        assertEquals(first.path("snapshotFingerprint"), duplicate.path("snapshotFingerprint"));
        assertEquals("1", duplicate.path("sourceRevision").asString());
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            entities.createNativeQuery("select set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", f[0].toString()).getSingleResult();
            entities.createNativeQuery("update repository.repository_connections set default_branch='stable' where repository_connection_id=:id")
                    .setParameter("id", f[2]).executeUpdate();
        });
        var configured = json.readTree(send("resolve", body(f[2], null), bearer).body()).path("data");
        assertNotEquals(first.path("configRevision"), configured.path("configRevision"));
        assertEquals(1, configured.path("targetGeneration").asLong());
        when(github.readBranch(any(), eq("refs/heads/main"))).thenReturn(Optional.empty());
        var absentResponse = send("resolve", body(f[2], null), bearer);
        assertEquals(200, absentResponse.statusCode(), absentResponse.body());
        var absent = json.readTree(absentResponse.body()).path("data");
        assertEquals("ABSENT", absent.path("targetState").asString());
        assertEquals("2", absent.path("sourceRevision").asString());
        assertEquals(2, absent.path("targetGeneration").asLong());
        assertTrue(absent.path("resolvedSha").isNull());
        assertEquals(2, json.readTree(send("resolve", body(f[2], null), bearer).body()).at("/data/targetGeneration").asLong());
        var restored = mock(CommitObservation.class);
        when(restored.getQueriedRepositoryId()).thenReturn(100L);
        when(restored.getSourceRepositoryId()).thenReturn(100L);
        when(restored.getSha()).thenReturn(A);
        when(github.readBranch(any(), eq("refs/heads/main"))).thenReturn(Optional.of(restored));
        var recreated = json.readTree(send("resolve", body(f[2], null), bearer).body()).path("data");
        assertEquals("3", recreated.path("sourceRevision").asString());
        assertEquals(3, recreated.path("targetGeneration").asLong());
        assertEquals(first.path("snapshotFingerprint"), recreated.path("snapshotFingerprint"));
    }

    @Test
    void prSnapshotKeepsBaseHeadMergeBaseAndForkRefDistinct() throws Exception {
        UUID[] f = fixture();
        var pr = mock(CommitObservation.class);
        when(pr.getQueriedRepositoryId()).thenReturn(100L);
        when(pr.getSourceRepositoryId()).thenReturn(200L);
        when(pr.getSha()).thenReturn(A);
        when(pr.getBaseRef()).thenReturn("refs/heads/main");
        when(pr.getBaseSha()).thenReturn("b".repeat(40));
        when(pr.getMergeBaseSha()).thenReturn("c".repeat(40));
        when(pr.getHeadRef()).thenReturn("refs/heads/topic");
        when(github.readPullRequest(any(), eq(42))).thenReturn(Optional.of(pr));
        String request = "{\"repositoryConnectionId\":\"" + f[2] + "\",\"targetKind\":\"PR\",\"targetRef\":\"42\"}";
        String bearer = token(f, List.of("source:resolve"));
        var response = send("resolve", request, bearer);
        assertEquals(200, response.statusCode(), response.body());
        var snapshot = json.readTree(response.body()).path("data");
        assertEquals(A, snapshot.path("resolvedSha").asString());
        assertEquals("b".repeat(40), snapshot.path("baseSha").asString());
        assertEquals("c".repeat(40), snapshot.path("mergeBaseSha").asString());
        assertEquals("100", snapshot.path("baseRepositoryId").asString());
        assertEquals("200", snapshot.path("sourceRepositoryId").asString());
        assertEquals("refs/heads/topic", snapshot.path("headRef").asString());
        when(pr.getHeadRef()).thenReturn("refs/heads/renamed-topic");
        var moved = json.readTree(send("resolve", request, bearer).body()).path("data");
        assertEquals("2", moved.path("sourceRevision").asString());
        assertEquals(2, moved.path("targetGeneration").asLong());
        assertNotEquals(snapshot.path("snapshotFingerprint"), moved.path("snapshotFingerprint"));
    }

    private static String body(UUID connection, String config) {
        return "{\"repositoryConnectionId\":\"" + connection + "\",\"targetKind\":\"TRACKED_BRANCH\","
                + "\"targetRef\":\"refs/heads/main\""
                + (config == null ? "" : ",\"boundHeadSha\":\"" + A + "\",\"configRevision\":\"" + config + "\"") + "}";
    }

    @Test
    void manifestPagesPinTheOccurrenceAndRetainRenameDeletionAndExactBlobIdentities() throws Exception {
        UUID[] f = fixture();
        String bearer = token(f, List.of("source:resolve", "source:content"));
        var snapshot = json.readTree(send("resolve", body(f[2], null), bearer).body()).path("data");
        String base = "b".repeat(40), oldBlob = "c".repeat(40), newBlob = "d".repeat(40);
        when(github.compare(any(), eq(base), eq(A))).thenReturn(new GitHubSourceClient.Comparison(base, A, base, true, List.of(
                new GitHubSourceClient.ChangedFile("src/A-New.java", "src/Old.java", "renamed"),
                new GitHubSourceClient.ChangedFile("src/Deleted.java", null, "removed"))));
        when(github.inspectBlob(any(), eq(base), anyString())).thenReturn(new GitHubSourceClient.BlobMetadata(oldBlob, 3L, "AVAILABLE"));
        when(github.inspectBlob(any(), eq(A), anyString())).thenReturn(new GitHubSourceClient.BlobMetadata(newBlob, 4L, "AVAILABLE"));
        var request = json.createObjectNode().put("repositoryConnectionId", f[2].toString())
                .put("targetKind", "TRACKED_BRANCH").put("targetRef", "refs/heads/main").put("headSha", A)
                .put("baseSha", base).put("targetGeneration", snapshot.path("targetGeneration").asLong())
                .put("configRevision", snapshot.path("configRevision").asString())
                .put("snapshotFingerprint", snapshot.path("snapshotFingerprint").asString())
                .put("mode", "MANIFEST").put("page", 0).put("size", 1);
        var first = send("content", request.toString(), bearer);
        assertEquals(200, first.statusCode(), first.body());
        var page = json.readTree(first.body()).path("data");
        assertEquals("COMPLETE", page.path("completeness").asString());
        assertTrue(page.path("hasMore").asBoolean());
        assertEquals(2, page.path("totalFiles").asInt());
        assertEquals("src/Old.java", page.at("/files/0/previousPath").asString());
        assertEquals(oldBlob, page.at("/files/0/baseBlob/blobSha").asString());
        assertEquals(newBlob, page.at("/files/0/headBlob/blobSha").asString());
        request.put("page", 1);
        var second = json.readTree(send("content", request.toString(), bearer).body()).path("data");
        assertFalse(second.path("hasMore").asBoolean());
        assertEquals("removed", second.at("/files/0/status").asString());
        assertEquals(oldBlob, second.at("/files/0/baseBlob/blobSha").asString());
        assertTrue(second.at("/files/0/headBlob").isNull());
        when(github.readBlobBySha(any(), eq(newBlob), eq("src/A-New.java")))
                .thenReturn(new GitHubSourceClient.ExactBlob("src/A-New.java", newBlob, "text", 4, "AVAILABLE"));
        request.put("mode", "FILE").put("page", 0).put("afterPath", "src/A-New.java").put("afterBlobSha", newBlob);
        var blob = send("content", request.toString(), bearer);
        assertEquals(200, blob.statusCode(), blob.body());
        assertEquals("text", json.readTree(blob.body()).at("/data/after/content").asString());
        request.put("afterBlobSha", oldBlob);
        assertProblem(send("content", request.toString(), bearer), 400, "INVALID_REQUEST");
        request.put("afterBlobSha", newBlob).put("targetGeneration", 99);
        assertProblem(send("content", request.toString(), bearer), 409, "STALE_SHA");
    }

    @Test
    void unresolvedManifestContentCannotBecomeComplete() throws Exception {
        UUID[] f = fixture();
        String bearer = token(f, List.of("source:resolve", "source:content"));
        var snapshot = json.readTree(send("resolve", body(f[2], null), bearer).body()).path("data");
        String base = "b".repeat(40);
        when(github.compare(any(), eq(base), eq(A))).thenReturn(new GitHubSourceClient.Comparison(base, A, base, true,
                List.of(new GitHubSourceClient.ChangedFile("data.bin", null, "added"))));
        when(github.inspectBlob(any(), eq(A), eq("data.bin")))
                .thenReturn(new GitHubSourceClient.BlobMetadata("c".repeat(40), 100L, "BINARY"));
        String request = json.createObjectNode().put("repositoryConnectionId", f[2].toString())
                .put("targetKind", "TRACKED_BRANCH").put("targetRef", "refs/heads/main").put("headSha", A)
                .put("baseSha", base).put("targetGeneration", 1)
                .put("configRevision", snapshot.path("configRevision").asString())
                .put("snapshotFingerprint", snapshot.path("snapshotFingerprint").asString())
                .put("mode", "MANIFEST").toString();
        var response = send("content", request, bearer);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("PARTIAL", json.readTree(response.body()).at("/data/completeness").asString());
        assertEquals("BINARY", json.readTree(response.body()).at("/data/files/0/headBlob/availability").asString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"config", "inactive", "untracked"})
    void contentFinalFenceRejectsConfigurationOrScopeChangesAfterLastSourceResolve(String change) throws Exception {
        UUID[] f = fixture();
        String bearer = token(f, List.of("source:resolve", "source:content"));
        var snapshot = json.readTree(send("resolve", body(f[2], null), bearer).body()).path("data");
        String base = "b".repeat(40);
        when(github.compare(any(), eq(base), eq(A))).thenReturn(new GitHubSourceClient.Comparison(base, A, base, true, List.of()));
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            if (calls.incrementAndGet() == 2) new TransactionTemplate(transactions).executeWithoutResult(status -> {
                entities.createNativeQuery("select set_config('app.tenant_id', :tenant, true)")
                        .setParameter("tenant", f[0].toString()).getSingleResult();
                String sql = switch (change) {
                    case "config" -> "UPDATE repository.repository_connections SET default_branch='changed' WHERE repository_connection_id=:id";
                    case "inactive" -> "UPDATE repository.repository_connections SET status='INACTIVE' WHERE repository_connection_id=:id";
                    default -> "UPDATE repository.tracked_branches SET active=false WHERE repository_connection_id=:id";
                };
                entities.createNativeQuery(sql).setParameter("id", f[2]).executeUpdate();
            });
            return result;
        }).when(resolver).resolve(any(), any());
        String request = json.createObjectNode().put("repositoryConnectionId", f[2].toString())
                .put("targetKind", "TRACKED_BRANCH").put("targetRef", "refs/heads/main").put("headSha", A)
                .put("baseSha", base).put("targetGeneration", snapshot.path("targetGeneration").asLong())
                .put("configRevision", snapshot.path("configRevision").asString())
                .put("snapshotFingerprint", snapshot.path("snapshotFingerprint").asString())
                .put("mode", "MANIFEST").toString();
        assertProblem(send("content", request, bearer), 409, "STALE_SHA");
        assertEquals(2, calls.get());
    }

    @Test
    void branchManifestUsesExactBaseToHeadDiffWhenMergeBaseDiffers() throws Exception {
        UUID[] f = fixture();
        String bearer = token(f, List.of("source:resolve", "source:content"));
        var snapshot = json.readTree(send("resolve", body(f[2], null), bearer).body()).path("data");
        String base = "b".repeat(40), merge = "c".repeat(40), blob = "d".repeat(40);
        when(github.compare(any(), eq(base), eq(A))).thenReturn(new GitHubSourceClient.Comparison(base, A, merge, true,
                List.of(new GitHubSourceClient.ChangedFile("base-only.md", null, "removed"))));
        when(github.inspectBlob(any(), eq(base), eq("base-only.md")))
                .thenReturn(new GitHubSourceClient.BlobMetadata(blob, 4L, "AVAILABLE"));
        var request = contentRequest(f[2], base, snapshot).put("mode", "MANIFEST");
        var response = send("content", request.toString(), bearer);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("COMPLETE", json.readTree(response.body()).at("/data/completeness").asString());
        assertEquals(blob, json.readTree(response.body()).at("/data/files/0/baseBlob/blobSha").asString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"BINARY", "TOO_LARGE"})
    void unavailableFileContentReturnsMetadataWithoutFetchingKnownUnreadableBlobs(String availability) throws Exception {
        UUID[] f = fixture();
        String bearer = token(f, List.of("source:resolve", "source:content"));
        var snapshot = json.readTree(send("resolve", body(f[2], null), bearer).body()).path("data");
        String base = "b".repeat(40), blob = "d".repeat(40);
        when(github.compare(any(), eq(base), eq(A))).thenReturn(new GitHubSourceClient.Comparison(base, A, base, true,
                List.of(new GitHubSourceClient.ChangedFile("large.bin", null, "added"))));
        when(github.inspectBlob(any(), eq(A), eq("large.bin")))
                .thenReturn(new GitHubSourceClient.BlobMetadata(blob, 70000L, availability));
        var request = contentRequest(f[2], base, snapshot).put("mode", "FILE")
                .put("afterPath", "large.bin").put("afterBlobSha", blob);
        var response = send("content", request.toString(), bearer);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("PARTIAL", json.readTree(response.body()).at("/data/completeness").asString());
        assertEquals(availability, json.readTree(response.body()).at("/data/after/availability").asString());
        assertTrue(json.readTree(response.body()).at("/data/after/content").isNull());
        verify(github, never()).readBlobBySha(any(), anyString(), anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"added", "removed", "modified", "renamed"})
    void fileChangesRetainTheRequiredExactBeforeAndAfterContent(String status) throws Exception {
        UUID[] f = fixture();
        String bearer = token(f, List.of("source:resolve", "source:content"));
        var snapshot = json.readTree(send("resolve", body(f[2], null), bearer).body()).path("data");
        String base = "b".repeat(40), oldBlob = "c".repeat(40), newBlob = "d".repeat(40);
        String path = "src/New.java", previous = "renamed".equals(status) ? "src/Old.java" : null;
        when(github.compare(any(), eq(base), eq(A))).thenReturn(new GitHubSourceClient.Comparison(base, A, base, true,
                List.of(new GitHubSourceClient.ChangedFile(path, previous, status))));
        String beforePath = previous == null ? path : previous;
        when(github.inspectBlob(any(), eq(base), eq(beforePath))).thenReturn(new GitHubSourceClient.BlobMetadata(oldBlob, 3L, "AVAILABLE"));
        when(github.inspectBlob(any(), eq(A), eq(path))).thenReturn(new GitHubSourceClient.BlobMetadata(newBlob, 4L, "AVAILABLE"));
        when(github.readBlobBySha(any(), eq(oldBlob), eq(beforePath))).thenReturn(new GitHubSourceClient.ExactBlob(beforePath, oldBlob, "old", 3, "AVAILABLE"));
        when(github.readBlobBySha(any(), eq(newBlob), eq(path))).thenReturn(new GitHubSourceClient.ExactBlob(path, newBlob, "text", 4, "AVAILABLE"));
        var request = contentRequest(f[2], base, snapshot).put("mode", "FILE");
        if (!"added".equals(status)) request.put("beforePath", beforePath).put("beforeBlobSha", oldBlob);
        if (!"removed".equals(status)) request.put("afterPath", path).put("afterBlobSha", newBlob);
        var response = send("content", request.toString(), bearer);
        assertEquals(200, response.statusCode(), response.body());
        var data = json.readTree(response.body()).path("data");
        assertEquals("COMPLETE", data.path("completeness").asString());
        if ("added".equals(status)) assertTrue(data.path("before").isNull());
        else {
            assertEquals(beforePath, data.at("/before/path").asString());
            assertEquals(oldBlob, data.at("/before/blobSha").asString());
            assertEquals("old", data.at("/before/content").asString());
        }
        if ("removed".equals(status)) assertTrue(data.path("after").isNull());
        else {
            assertEquals(path, data.at("/after/path").asString());
            assertEquals(newBlob, data.at("/after/blobSha").asString());
            assertEquals("text", data.at("/after/content").asString());
        }
    }

    @Test
    void oldBindingTokenCannotReadAfterDisconnectAndReactivation() throws Exception {
        UUID[] f = fixture();
        long original = bindingRevision(f);
        String oldToken = token(f, List.of("source:resolve"), claims -> claims.claim("test_binding_revision", original));
        var first = send("resolve", body(f[2], null), oldToken);
        assertEquals(200, first.statusCode(), first.body());
        for (String state : List.of("INACTIVE", "ACTIVE")) tenantTransaction(f, () -> entities.createNativeQuery(
                "UPDATE repository.repository_connections SET status=:state WHERE repository_connection_id=:id")
                .setParameter("state", state).setParameter("id", f[2]).executeUpdate());
        long current = bindingRevision(f);
        assertTrue(current > original);
        clearInvocations(github, tokens);
        assertProblem(send("resolve", body(f[2], null), oldToken), 403, "FORBIDDEN_SCOPE");
        verifyNoInteractions(github, tokens);
        String fresh = token(f, List.of("source:resolve"), claims -> claims.claim("test_binding_revision", current));
        var accepted = send("resolve", body(f[2], null), fresh);
        assertEquals(200, accepted.statusCode(), accepted.body());
        assertEquals(json.readTree(first.body()).at("/data/sourceRevision").asString(),
                json.readTree(accepted.body()).at("/data/sourceRevision").asString());
    }

    @Test
    void bindingRevisionChangedDuringProviderReadCannotCommitAnObservation() throws Exception {
        UUID[] f = fixture();
        long original = bindingRevision(f);
        String bearer = token(f, List.of("source:resolve"), claims -> claims.claim("test_binding_revision", original));
        var observed = mock(CommitObservation.class);
        when(observed.getQueriedRepositoryId()).thenReturn(100L);
        when(observed.getSourceRepositoryId()).thenReturn(100L);
        when(observed.getSha()).thenReturn(A);
        when(github.readBranch(any(), eq("refs/heads/main"))).thenAnswer(invocation -> {
            tenantTransaction(f, () -> entities.createNativeQuery(
                    "UPDATE repository.repository_connections SET binding_revision=NULL WHERE repository_connection_id=:id")
                    .setParameter("id", f[2]).executeUpdate());
            return Optional.of(observed);
        });
        assertProblem(send("resolve", body(f[2], null), bearer), 403, "FORBIDDEN_SCOPE");
        assertTrue(bindingRevision(f) > original);
        assertEquals(0L, tenantTransaction(f, () -> ((Number) entities.createNativeQuery(
                "SELECT count(*) FROM repository.source_target_heads WHERE repository_connection_id=:id")
                .setParameter("id", f[2]).getSingleResult()).longValue()));
    }

    @Test
    void inspectPathsVerifiesExistenceAndAvailabilityAtHeadShaAndRejectsInvalidPaths() throws Exception {
        UUID[] f = fixture();
        String bearer = token(f, List.of("source:content"));
        String blob = "c".repeat(40);
        when(github.inspectBlob(any(), eq(A), eq("src/App.java")))
                .thenReturn(new GitHubSourceClient.BlobMetadata(blob, 128L, "AVAILABLE"));
        when(github.inspectBlob(any(), eq(A), eq("src/Missing.java")))
                .thenReturn(new GitHubSourceClient.BlobMetadata(null, null, "MISSING"));

        var partial = send("content", """
                {"repositoryConnectionId":"%s","targetKind":"TRACKED_BRANCH","targetRef":"refs/heads/main","headSha":"%s","mode":"INSPECT_PATHS","paths":["src/App.java","src/Missing.java"]}
                """.formatted(f[2], A), bearer);
        assertEquals(200, partial.statusCode(), partial.body());
        var partialData = json.readTree(partial.body()).path("data");
        assertEquals("PARTIAL", partialData.path("completeness").asString());
        assertEquals("AVAILABLE", partialData.at("/inspectedPaths/0/availability").asString());
        assertEquals(blob, partialData.at("/inspectedPaths/0/blobSha").asString());
        assertEquals("MISSING", partialData.at("/inspectedPaths/1/availability").asString());
        assertTrue(partialData.at("/inspectedPaths/1/blobSha").isNull());

        var complete = send("content", """
                {"repositoryConnectionId":"%s","targetKind":"TRACKED_BRANCH","targetRef":"refs/heads/main","headSha":"%s","mode":"INSPECT_PATHS","paths":["src/App.java"]}
                """.formatted(f[2], A), bearer);
        assertEquals(200, complete.statusCode(), complete.body());
        assertEquals("COMPLETE", json.readTree(complete.body()).at("/data/completeness").asString());

        for (String invalidBody : List.of(
                """
                {"repositoryConnectionId":"%s","targetKind":"TRACKED_BRANCH","targetRef":"refs/heads/main","headSha":"%s","mode":"INSPECT_PATHS","paths":[]}
                """.formatted(f[2], A),
                """
                {"repositoryConnectionId":"%s","targetKind":"TRACKED_BRANCH","targetRef":"refs/heads/main","headSha":"%s","mode":"INSPECT_PATHS","paths":["../secret.txt"]}
                """.formatted(f[2], A),
                """
                {"repositoryConnectionId":"%s","targetKind":"TRACKED_BRANCH","targetRef":"refs/heads/main","headSha":"%s","mode":"INSPECT_PATHS","paths":["/etc/passwd"]}
                """.formatted(f[2], A),
                """
                {"repositoryConnectionId":"%s","targetKind":"TRACKED_BRANCH","targetRef":"refs/heads/main","headSha":"%s","mode":"INSPECT_PATHS","paths":["src/App.java","src/App.java"]}
                """.formatted(f[2], A))) {
            assertProblem(send("content", invalidBody, bearer), 400, "INVALID_REQUEST");
        }
    }

    private long bindingRevision(UUID[] fixture) {
        return tenantTransaction(fixture, () -> ((Number) entities.createNativeQuery(
                "SELECT binding_revision FROM repository.repository_connections WHERE repository_connection_id=:id")
                .setParameter("id", fixture[2]).getSingleResult()).longValue());
    }

    private <T> T tenantTransaction(UUID[] fixture, java.util.function.Supplier<T> work) {
        return new TransactionTemplate(transactions).execute(status -> {
            entities.createNativeQuery("select set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", fixture[0].toString()).getSingleResult();
            return work.get();
        });
    }

    private tools.jackson.databind.node.ObjectNode contentRequest(UUID connection, String base, tools.jackson.databind.JsonNode snapshot) {
        return json.createObjectNode().put("repositoryConnectionId", connection.toString())
                .put("targetKind", "TRACKED_BRANCH").put("targetRef", "refs/heads/main").put("headSha", A)
                .put("baseSha", base).put("targetGeneration", snapshot.path("targetGeneration").asLong())
                .put("configRevision", snapshot.path("configRevision").asString())
                .put("snapshotFingerprint", snapshot.path("snapshotFingerprint").asString());
    }

    private UUID[] fixture() {
        UUID tenant = UUID.randomUUID(), workspace = UUID.randomUUID();
        tenants.add(tenant);
        UUID connection = new TransactionTemplate(transactions).execute(status -> {
            entities.createNativeQuery("select set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", tenant.toString()).getSingleResult();
            var installation = new GithubConnectionEntity(tenant, "42", "test-only.pem", "CONNECTED", null);
            entities.persist(installation);
            var repository = new RepositoryConnectionEntity(tenant, workspace, installation.getGithubConnectionId(),
                    "100", "main", "ACTIVE");
            entities.persist(repository);
            entities.persist(new TrackedBranchEntity(tenant, repository.getRepositoryConnectionId(), "refs/heads/main"));
            return repository.getRepositoryConnectionId();
        });
        var access = mock(RepositoryAccess.class);
        when(tokens.openRepository(any(), anyString(), anyString(), anyString(), anyString())).thenReturn(access);
        var commit = mock(CommitObservation.class);
        when(commit.getQueriedRepositoryId()).thenReturn(100L);
        when(commit.getSourceRepositoryId()).thenReturn(100L);
        when(commit.getSha()).thenReturn(A);
        when(github.readBranch(any(), eq("refs/heads/main"))).thenReturn(Optional.of(commit));
        return new UUID[]{tenant, workspace, connection};
    }

    private static String token(UUID[] fixture, List<String> permissions) throws Exception {
        return token(fixture, permissions, builder -> { });
    }

    private static String token(UUID[] fixture, List<String> permissions, java.util.function.Consumer<JWTClaimsSet.Builder> customize) throws Exception {
        var builder = new JWTClaimsSet.Builder().issuer(ISSUER).audience("s02-test")
                .subject("test-s04").issueTime(Date.from(Instant.now()))
                .expirationTime(Date.from(Instant.now().plusSeconds(60)))
                .claim("test_identity", "service").claim("test_tenant", fixture[0].toString())
                .claim("test_workspace", fixture[1].toString()).claim("test_repository", fixture[2].toString())
                .claim("test_permissions", permissions);
        customize.accept(builder);
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), builder.build());
        jwt.sign(new RSASSASigner((RSAPrivateKey) KEY.getPrivate()));
        return jwt.serialize();
    }

    private static KeyPair keyPair() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception failure) { throw new IllegalStateException(failure); }
    }

    private static JwtDecoder testJwtDecoder() {
        var decoder = NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEY.getPublic()).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(ISSUER),
                new JwtClaimValidator<List<String>>("aud", audience -> audience != null && audience.contains("s02-test"))));
        return decoder;
    }

    private static SourceServiceIdentityMapper testIdentities() {
        // Claim names below belong exclusively to the test issuer, not a production contract.
        return jwt -> {
            if (Boolean.TRUE.equals(jwt.getClaimAsBoolean("test_reject_with_internal_failure"))) {
                throw new IllegalStateException("TEST-AUTH-ADAPTER-FAILURE");
            }
            if (!"service".equals(jwt.getClaimAsString("test_identity")) || !"test-s04".equals(jwt.getSubject())) {
                throw new BadCredentialsException("Not a test workload");
            }
            return new SourceServiceAuthentication(jwt.getSubject(), new SourceScope(
                    UUID.fromString(jwt.getClaimAsString("test_tenant")),
                    UUID.fromString(jwt.getClaimAsString("test_workspace")), jwt.getExpiresAt(),
                    jwt.hasClaim("test_binding_revision") ? ((Number) jwt.getClaims().get("test_binding_revision")).longValue() : null),
                    UUID.fromString(jwt.getClaimAsString("test_repository")),
                    jwt.getClaimAsStringList("test_permissions").stream().map(SimpleGrantedAuthority::new).toList());
        };
    }

    @AfterEach
    void cleanTestFixtures() throws Exception {
        try (var connection = flyway.getConfiguration().getDataSource().getConnection()) {
            connection.setAutoCommit(false);
            for (UUID tenant : tenants) {
                try (var scope = connection.prepareStatement("select set_config('app.tenant_id', ?, true)")) {
                    scope.setString(1, tenant.toString()); scope.execute();
                }
                for (String table : List.of("source_target_heads", "tracked_branches", "repository_connections", "github_connections")) {
                    try (var statement = connection.prepareStatement("delete from repository." + table + " where tenant_id = ?")) {
                        statement.setObject(1, tenant); statement.executeUpdate();
                    }
                }
                connection.commit();
            }
        }
    }
}
