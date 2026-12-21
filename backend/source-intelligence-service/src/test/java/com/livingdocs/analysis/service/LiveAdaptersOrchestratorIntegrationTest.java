package com.livingdocs.analysis.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.livingdocs.analysis.client.C2SnapshotClient;
import com.livingdocs.analysis.kafka.C1RepositoryEventDecoder;
import com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.Coordinates;
import com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.Event;
import com.livingdocs.analysis.port.SourceAuthorityPort;
import com.livingdocs.analysis.port.ScopeAuthorizationPort;
import com.livingdocs.analysis.port.ScopeAuthorizationPort.WorkerScopeRequest;
import com.livingdocs.analysis.repository.AnalysisWorkerStore;
import com.livingdocs.analysis.security.S03TenantContext;
import org.springframework.jdbc.core.JdbcTemplate;
import com.livingdocs.analysis.service.impl.AnalysisJobWorker;
import io.micrometer.core.instrument.MeterRegistry;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("db")
@Testcontainers
class LiveAdaptersOrchestratorIntegrationTest {

	static {
		TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
	}

	private static final String ISSUER = "urn:livingdocs:s01";
	private static final String AUDIENCE = "livingdocs-api";
	private static final String SHA_BEFORE = "b".repeat(40);
	private static final String PR_BASE_TIP = "e".repeat(40);
	private static final String SHA_AFTER = "a".repeat(40);
	private static final String FINGERPRINT = "f".repeat(64);
	private static final String MAPPING_FP = "c".repeat(64);
	private static final String BLOB_BEFORE = "1".repeat(40);
	private static final String BLOB_AFTER = "2".repeat(40);

	private static final String REMOVED_CLASS_SOURCE = """
			package com.example;
			public class RemovedService {
			    public String greet(String name) {
			        return "hi " + name;
			    }
			}
			""";
	private static final String MODIFIED_BEFORE_SOURCE = """
			package com.example;
			public class OrderService {
			    public void place(String id) {
			        System.out.println(id);
			    }
			}
			""";
	private static final String MODIFIED_AFTER_SOURCE = """
			package com.example;
			public class OrderService {
			    public void place(String id) {
			        if (id != null) {
			            System.out.println("v2:" + id);
			        }
			    }
			}
			""";

	private static final UUID ACTOR_ID = UUID.randomUUID();
	private static final UUID TENANT_ID = UUID.randomUUID();
	private static final UUID WORKSPACE_ID = UUID.randomUUID();
	private static final UUID REPO_ID = UUID.randomUUID();
	private static final UUID DOC_ID = UUID.randomUUID();
	private static final UUID DOC_VER_ID = UUID.randomUUID();
	private static final UUID LINK_REMOVED = UUID.randomUUID();
	private static final UUID LINK_MODIFIED = UUID.randomUUID();

	private static final JsonMapper JSON = new JsonMapper();
	private static final AtomicReference<String> MODE = new AtomicReference<>("removed");

	private static RSAKey rsaKey;
	private static HttpServer authorityStub;
	private static Path secretFile;

	@Container
	static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17")
			.withDatabaseName("livingdocs")
			.withUsername("postgres")
			.withPassword("postgres")
			.withInitScript("s03-test-schema.sql");

	static {
		try {
			rsaKey = new RSAKeyGenerator(2048).keyID("live-orch-test-key").generate();
			secretFile = Files.createTempFile("liv127-live-orch-", ".secret");
			Files.writeString(secretFile, "test-s03-secret");
			authorityStub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			authorityStub.createContext("/", LiveAdaptersOrchestratorIntegrationTest::handleAuthority);
			authorityStub.start();
		} catch (Exception ex) {
			throw new ExceptionInInitializerError(ex);
		}
	}

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) {
		String base = "http://127.0.0.1:" + authorityStub.getAddress().getPort();
		registry.add("DB_URL", POSTGRES::getJdbcUrl);
		registry.add("DB_SCHEMA", () -> "intelligence");
		registry.add("DB_USERNAME", () -> "ld_s03_app");
		registry.add("DB_PASSWORD", () -> "test_app_password");
		registry.add("FLYWAY_USERNAME", POSTGRES::getUsername);
		registry.add("FLYWAY_PASSWORD", POSTGRES::getPassword);

		registry.add("livingdocs.c2.enabled", () -> "true");
		registry.add("livingdocs.c2.identity-base-url", () -> base);
		registry.add("livingdocs.c2.repository-base-url", () -> base);
		registry.add("livingdocs.c2.document-base-url", () -> base);
		registry.add("livingdocs.c2.secret-path", () -> secretFile.toAbsolutePath().toString());
		registry.add("livingdocs.c2.allow-insecure-loopback", () -> "true");

		registry.add("livingdocs.security.issuer-uri", () -> ISSUER);
		registry.add("livingdocs.security.jwk-set-uri", () -> base + "/.well-known/jwks.json");
		registry.add("livingdocs.security.audience", () -> AUDIENCE);
	}

	@AfterAll
	static void cleanup() throws IOException {
		if (authorityStub != null) {
			authorityStub.stop(0);
		}
		if (secretFile != null) {
			Files.deleteIfExists(secretFile);
		}
	}

	@LocalServerPort
	int port;

    @Autowired DriftAnalysisOrchestratorService orchestrator;
    @Autowired RepositoryEventAdmissionService admission;
    @Autowired AnalysisWorkerStore jobs;
    @Autowired C2SnapshotClient sourceClient;
    @Autowired SourceAuthorityPort authority;
    @Autowired ScopeAuthorizationPort scopeAuthorization;
    @Autowired MeterRegistry metrics;

    private final HttpClient http = HttpClient.newHttpClient();

    @Autowired WebApplicationContext context;
    @Autowired S03TenantContext tenants;
    @Autowired JdbcTemplate jdbc;

    @Test
    void api097EvaluatesOnlyInlineLinksAndNeverMutatesAnalysis() throws Exception {
        var before = analysisCounts();
        var token = serviceToken(Map.of());
        MODE.set("removed");
        var unchanged = impact(token, SHA_AFTER);
        assertThat(unchanged.statusCode()).as(unchanged.body()).isEqualTo(200);
        assertThat(unchanged.body()).contains("NO_RELEVANT_IMPACT", "VERIFIED", "UNCHANGED_SHA");
        var removed = impact(token, SHA_BEFORE);
        assertThat(removed.body()).contains("RELEVANT_IMPACT", "ACTIONABLE", "RemovedService.java");
        MODE.set("config-changed");
        assertThat(impact(token, SHA_AFTER).body()).contains("INCONCLUSIVE", "REJECTED");
        MODE.set("unavailable");
        assertThat(impact(token, SHA_AFTER).body()).contains("INCONCLUSIVE", "REJECTED");
        MODE.set("removed");
        // PR base tip differs from the actual GitHub comparison start (merge base).
        assertThat(impact(token, PR_BASE_TIP).body()).contains("INCONCLUSIVE", "PARTIAL");
        MODE.set("partial");
        assertThat(impact(token, SHA_BEFORE).body()).contains("INCONCLUSIVE", "PARTIAL");
        assertThat(analysisCounts()).isEqualTo(before);
    }

    @Test
    void api097RequiresServiceAuthenticationAndValidBody() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", jakarta.servlet.Filter.class)).build();
        var path = "/internal/v1/revalidation/impact";
        mvc.perform(post(path).contentType("application/json").content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(post(path).header("Authorization", "Bearer " + serviceToken(Map.of()))
                .contentType("application/json").content("{}")).andExpect(status().isBadRequest());
    }

    @Test
    void api097RejectsUserJwtAndMismatchedServiceClaims() throws Exception {
        assertThat(impact(signUserToken(), SHA_AFTER).statusCode()).isEqualTo(401);
        for (var invalid : List.of(Map.of("sub", "workload:s03"), Map.of("aud", "livingdocs-api"),
                Map.of("operation", "source:resolve"), Map.of("http_method", "GET"),
                Map.of("http_path", "/internal/v1/source/resolve"), Map.of("token_use", "access"))) {
            assertThat(impact(serviceToken(invalid), SHA_AFTER).statusCode()).as(invalid.toString()).isEqualTo(401);
        }
        for (String field : List.of("tenant_id", "workspace_id", "repository_connection_id")) {
            var response = impact(serviceToken(Map.of(field, UUID.randomUUID().toString())), SHA_AFTER);
            assertThat(response.statusCode()).as(response.body()).isEqualTo(403);
        }
        assertThat(impact(serviceToken(Map.of()), "0".repeat(40)).statusCode()).isEqualTo(400);
    }

    private Map<String, Object> analysisCounts() {
        return tenants.readInTenant(TENANT_ID, () -> jdbc.queryForMap("""
                SELECT (SELECT count(*) FROM intelligence.analysis_jobs) AS jobs,
                       (SELECT count(*) FROM intelligence.drift_issues) AS issues,
                       (SELECT count(*) FROM intelligence.target_analysis_fences) AS fences,
                       (SELECT count(*) FROM intelligence.analysis_findings) AS findings
                """));
    }

    private HttpResponse<String> impact(String token, String boundSha) throws Exception {
        var body = Map.ofEntries(Map.entry("tenantId", TENANT_ID), Map.entry("workspaceId", WORKSPACE_ID),
                Map.entry("repositoryConnectionId", REPO_ID), Map.entry("documentId", DOC_ID),
                Map.entry("documentVersionId", DOC_VER_ID), Map.entry("targetKind", "PULL_REQUEST"),
                Map.entry("targetRef", "refs/pull/42/head"), Map.entry("boundSha", boundSha),
                Map.entry("currentHeadSha", SHA_AFTER), Map.entry("correlationId", "test-revalidation"),
                Map.entry("sourceLinks", List.of(Map.of("sourceLinkId", LINK_REMOVED,
                        "sourcePath", "src/main/java/com/example/RemovedService.java"))));
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/internal/v1/revalidation/impact"))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String serviceToken(Map<String, String> overrides) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer(ISSUER).audience("livingdocs-s03-internal")
                .subject("workload:s04").issueTime(new Date()).expirationTime(Date.from(Instant.now().plusSeconds(60)))
                .claim("token_use", "service").claim("operation", "revalidation:impact").claim("http_method", "POST")
                .claim("http_path", "/internal/v1/revalidation/impact").claim("tenant_id", TENANT_ID.toString())
                .claim("workspace_id", WORKSPACE_ID.toString()).claim("repository_connection_id", REPO_ID.toString());
        overrides.forEach(claims::claim);
        var token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(rsaKey.getKeyID()).build(),
                claims.build());
        token.sign(new RSASSASigner(rsaKey.toPrivateKey()));
        return token.serialize();
    }

    @Test
    void runsDurableWorkerThroughAdaptersToPersistedReadEndpoints() throws Exception {
        var worker = new AnalysisJobWorker(jobs, sourceClient, authority, orchestrator, metrics, 300, 4);
        String userJwt = signUserToken();
        MODE.set("removed");
        UUID job1Id = admit("PULL_REQUEST", "refs/pull/42/head", PR_BASE_TIP, 1);
        assertThat(JSON.readTree(get("/api/v1/analysis-jobs/" + job1Id, userJwt).body())
                .path("data").path("status").asString()).isEqualTo("QUEUED");
        worker.runOnce();

        MODE.set("modified");
        UUID job2Id = admit("TRACKED_BRANCH", "refs/heads/main", SHA_BEFORE, 2);
        worker.runOnce();
        assertThat(JSON.readTree(get("/api/v1/analysis-jobs/" + job2Id, userJwt).body())
                .path("data").path("status").asString()).isEqualTo("COMPLETED");
        assertThat(get("/api/v1/repositories/" + REPO_ID + "/analysis-jobs?status=COMPLETED", userJwt).statusCode())
                .isEqualTo(200);


		// Query persisted job & evidence through public HTTP read endpoints
		var job1Http = get("/api/v1/analysis-jobs/" + job1Id, userJwt);
		assertThat(job1Http.statusCode()).isEqualTo(200);
		assertThat(JSON.readTree(job1Http.body()).path("data").path("status").asString()).isEqualTo("COMPLETED");

		var evidence1Http = get("/api/v1/analysis-jobs/" + job1Id + "/evidence", userJwt);
		assertThat(evidence1Http.statusCode()).isEqualTo(200);
		JsonNode ev1 = JSON.readTree(evidence1Http.body()).path("data").path("items");
		assertThat(ev1.size()).isGreaterThanOrEqualTo(1);
		assertThat(ev1.get(0).path("location").path("sourcePath").asString())
				.isEqualTo("src/main/java/com/example/RemovedService.java");

		var issuesHttp = get("/api/v1/repositories/" + REPO_ID + "/drift-issues", userJwt);
		assertThat(issuesHttp.statusCode()).isEqualTo(200);
		JsonNode issues = JSON.readTree(issuesHttp.body()).path("data").path("items");
		assertThat(issues.size()).isEqualTo(2);

		String issueId = issues.get(0).path("driftIssueId").asString();
		assertThat(get("/api/v1/drift-issues/" + issueId, userJwt).statusCode()).isEqualTo(200);
		var issueEv = get("/api/v1/drift-issues/" + issueId + "/evidence", userJwt);
		assertThat(issueEv.statusCode()).isEqualTo(200);
		assertThat(JSON.readTree(issueEv.body()).path("data").path("items").size()).isGreaterThanOrEqualTo(1);
	}

    @Test
    void expiredWorkerClaimRecoversSameJobAndRecordsInitialAssessmentWithoutBaseline() throws Exception {
        MODE.set("initial");
        UUID id = admit("TRACKED_BRANCH", "refs/heads/initial-baseline", null, 3);
        var first = jobs.claim(1, 4).orElseThrow();
        assertThat(first.jobId()).isEqualTo(id);
        var original = scopeRequest(first, "workload:s03", Set.of("s03:analysis:execute"));
        assertThat(scopeAuthorization.verifyWorkerScope(original).isAuthorized()).isTrue();
        assertThat(scopeAuthorization.verifyWorkerScope(scopeRequest(first, "workload:s04",
                Set.of("s03:analysis:execute"))).isAuthorized()).isFalse();
        assertThat(scopeAuthorization.verifyWorkerScope(scopeRequest(first, "workload:s03",
                Set.of("authorization:evaluate"))).isAuthorized()).isFalse();
        Thread.sleep(1200);
        assertThat(scopeAuthorization.verifyWorkerScope(original).isAuthorized()).isFalse();
        var worker = new AnalysisJobWorker(jobs, sourceClient, authority, orchestrator, metrics, 300, 4);
        worker.runOnce();
        String userJwt = signUserToken();
        var job = JSON.readTree(get("/api/v1/analysis-jobs/" + id, userJwt).body()).path("data");
        assertThat(job.path("status").asString()).isEqualTo("COMPLETED");
        assertThat(job.path("overallOutcome").asString()).isEqualTo("INCONCLUSIVE");
        assertThat(job.path("safeDiagnostics").get(0).path("reasonCode").asString())
                .isEqualTo("INITIAL_SNAPSHOT_BASELINE_UNAVAILABLE");
        assertThat(scopeAuthorization.verifyWorkerScope(original).isAuthorized()).isFalse();
    }

    @Test
    void staleGenerationAndChangedPolicyCannotApplyWorkerEffects() throws Exception {
        var worker = new AnalysisJobWorker(jobs, sourceClient, authority, orchestrator, metrics, 300, 2);
        MODE.set("stale");
        UUID stale = admit("TRACKED_BRANCH", "refs/heads/older", SHA_BEFORE, 4);
        worker.runOnce();
        MODE.set("config-changed");
        UUID policyChanged = admit("TRACKED_BRANCH", "refs/heads/config-changed", SHA_BEFORE, 5);
        worker.runOnce();
        String userJwt = signUserToken();
        for (UUID id : List.of(stale, policyChanged)) {
            var job = JSON.readTree(get("/api/v1/analysis-jobs/" + id, userJwt).body()).path("data");
            assertThat(job.path("status").asString()).isEqualTo("SUPPRESSED");
            assertThat(job.path("overallOutcome").asString()).isNotEqualTo("NO_IMPACT");
            var evidence = JSON.readTree(get("/api/v1/analysis-jobs/" + id + "/evidence", userJwt).body());
            assertThat(evidence.path("data").path("items").size()).isZero();
        }
    }

    private static WorkerScopeRequest scopeRequest(AnalysisWorkerStore.Claim claim, String principal,
                                                   Set<String> capabilities) {
        return new WorkerScopeRequest(principal, claim.tenantId(), claim.workspaceId(), claim.repositoryId(),
                claim.externalKey(), claim.attemptId(), capabilities, claim.jobId());
    }

    private UUID admit(String kind, String targetRef, String baseSha, long offset) {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("targetGeneration", 12);
        if ("PULL_REQUEST".equals(kind)) {
            source.put("pullRequest", Map.of("baseRef", "refs/heads/main", "headRepository",
                    Map.of("providerRepositoryId", "123")));
        }
        String immutableFacts = JSON.writeValueAsString(Map.of(
                "scope", Map.of("bindingRevision", 1, "policyRevision", 1, "repository",
                        Map.of("providerRepositoryId", "123")),
                "source", source));
        String key = C1RepositoryEventDecoder.sha256((kind + offset).getBytes(StandardCharsets.UTF_8));
        return admission.admit(new Event(UUID.randomUUID(), UUID.randomUUID(), "fixture-delivery", TENANT_ID,
                WORKSPACE_ID, REPO_ID, kind, targetRef, baseSha, SHA_AFTER, key, key, key, immutableFacts,
                new Coordinates(C1RepositoryEventDecoder.TOPIC, 0, offset))).jobId();
    }

	private HttpResponse<String> get(String path, String jwt) throws Exception {
		return http.send(
				HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
						.header("Authorization", "Bearer " + jwt)
						.GET()
						.build(),
				HttpResponse.BodyHandlers.ofString());
	}

	private static String signUserToken() throws Exception {
		Instant now = Instant.now();
		JWTClaimsSet claims = new JWTClaimsSet.Builder()
				.issuer(ISSUER)
				.audience(AUDIENCE)
				.subject(ACTOR_ID.toString())
				.issueTime(Date.from(now))
				.expirationTime(Date.from(now.plusSeconds(300)))
				.build();
		SignedJWT signed = new SignedJWT(
				new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(rsaKey.getKeyID()).type(JOSEObjectType.JWT).build(),
				claims);
		signed.sign(new RSASSASigner(rsaKey.toPrivateKey()));
		return signed.serialize();
	}

	private static void handleAuthority(HttpExchange exchange) throws IOException {
		String path = exchange.getRequestURI().getPath();
		if (path.equals("/.well-known/jwks.json")) {
			byte[] bytes = new JWKSet(rsaKey.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
			return;
		}
		if (path.equals("/api/v1/users/me/access-context")) {
			ok(exchange, "ACCESS_CONTEXT_LOADED", Map.of(
					"identityId", ACTOR_ID.toString(),
					"tenantId", TENANT_ID.toString(),
					"tenantRoles", List.of(),
					"tenantPermissions", List.of(),
					"authzRevision", 19L,
					"evaluatedAt", Instant.now().toString(),
					"workspaceGrants", List.of(Map.of(
							"workspaceId", WORKSPACE_ID.toString(),
							"roles", List.of("DEVELOPER"),
							"permissions", List.of("ANALYSIS_READ", "DRIFT_READ"),
							"repositoryIds", List.of(REPO_ID.toString())))));
			return;
		}
		if (path.equals("/internal/v1/auth/service-tokens")) {
			ok(exchange, "SERVICE_TOKEN_ISSUED", Map.of(
					"accessToken", "svc-token",
					"tokenType", "Bearer",
					"expiresIn", 60));
			return;
		}
		JsonNode req = JSON.readTree(exchange.getRequestBody().readAllBytes());
		if (path.equals("/internal/v1/authorization/evaluate")) {
			ok(exchange, "AUTHORIZATION_EVALUATED", Map.of(
					"decisionId", UUID.randomUUID().toString(),
					"decision", "ALLOW",
					"action", req.path("action").asString(),
					"tenantId", req.path("tenantId").asString(),
					"workspaceId", req.path("workspaceId").asString(),
					"repositoryConnectionId", req.path("repositoryConnectionId").asString(),
					"authzRevision", 19L,
					"evaluatedAt", Instant.now().toString()));
			return;
		}
		if (path.equals("/internal/v1/source/validate")) {
            if ("config-changed".equals(MODE.get())) {
                problem(exchange, 409, "CONFIG_CHANGED");
                return;
            }
			ok(exchange, "SOURCE_VALIDATED", Map.ofEntries(
					Map.entry("validationStatus", "PASS"),
					Map.entry("reason", "CURRENT"),
					Map.entry("validationId", UUID.randomUUID().toString()),
					Map.entry("tenantId", TENANT_ID.toString()),
					Map.entry("workspaceId", WORKSPACE_ID.toString()),
					Map.entry("repositoryConnectionId", REPO_ID.toString()),
					Map.entry("targetKind", req.path("targetKind").asString()),
					Map.entry("targetRef", req.path("targetRef").asString()),
					Map.entry("validatedHeadSha", SHA_AFTER),
					Map.entry("configRevision", "v1:1:1"),
					Map.entry("sourceRevision", "12"),
                    Map.entry("eventAuthorityVerified", !req.path("eventAuthority").isMissingNode()),
					Map.entry("checkedAt", Instant.now().toString()),
					Map.entry("expiresAt", Instant.now().plusSeconds(120).toString())));
			return;
		}
		if (path.equals("/internal/v1/source/resolve")) {
            if ("unavailable".equals(MODE.get())) {
                problem(exchange, 503, "SOURCE_UNAVAILABLE");
                return;
            }
			Map<String, Object> data = new LinkedHashMap<>();
			data.put("tenantId", TENANT_ID.toString());
			data.put("workspaceId", WORKSPACE_ID.toString());
			data.put("repositoryConnectionId", REPO_ID.toString());
			data.put("targetKind", req.path("targetKind").asString());
			data.put("targetRef", req.path("targetRef").asString());
			data.put("targetState", "PRESENT");
			data.put("resolvedSha", SHA_AFTER);
			data.put("configRevision", "v1:1:1");
			data.put("sourceRevision", "12");
			data.put("targetGeneration", "stale".equals(MODE.get()) ? 13L : 12L);
            data.put("baseRepositoryId", "123");
            data.put("sourceRepositoryId", "123");
            data.put("baseRef", "refs/heads/main");
			data.put("baseSha", "PR".equals(req.path("targetKind").asString()) ? PR_BASE_TIP : SHA_BEFORE);
			data.put("mergeBaseSha", SHA_BEFORE);
			data.put("snapshotFingerprint", FINGERPRINT);
			ok(exchange, "SOURCE_RESOLVED", data);
			return;
		}
		if (path.equals("/internal/v1/source/content")) {
			boolean removedMode = "removed".equals(MODE.get());
			String filePath = removedMode
					? "src/main/java/com/example/RemovedService.java"
					: "src/main/java/com/example/OrderService.java";
			String beforeText = removedMode ? REMOVED_CLASS_SOURCE : MODIFIED_BEFORE_SOURCE;
			String afterText = MODIFIED_AFTER_SOURCE;
			long beforeSize = beforeText.getBytes(StandardCharsets.UTF_8).length;
			long afterSize = afterText.getBytes(StandardCharsets.UTF_8).length;

			if ("MANIFEST".equals(req.path("mode").asString())) {
				Map<String, Object> mf = new LinkedHashMap<>();
				mf.put("path", filePath);
				mf.put("status", removedMode ? "removed" : "modified");
				mf.put("baseBlob", Map.of("blobSha", BLOB_BEFORE, "byteSize", beforeSize, "availability", "AVAILABLE"));
				if (!removedMode) {
					mf.put("headBlob", Map.of("blobSha", BLOB_AFTER, "byteSize", afterSize, "availability", "AVAILABLE"));
				}
				ok(exchange, "SOURCE_CONTENT_READ", Map.ofEntries(
						Map.entry("repositoryConnectionId", REPO_ID.toString()),
						Map.entry("targetKind", req.path("targetKind").asString()),
						Map.entry("targetRef", req.path("targetRef").asString()),
						Map.entry("headSha", SHA_AFTER),
						Map.entry("baseSha", "PR".equals(req.path("targetKind").asString()) ? PR_BASE_TIP : SHA_BEFORE),
                        Map.entry("mergeBaseSha", SHA_BEFORE),
                        Map.entry("sourceRepositoryId", "123"),
						Map.entry("configRevision", "v1:1:1"),
						Map.entry("targetGeneration", 12L),
						Map.entry("snapshotFingerprint", FINGERPRINT),
						Map.entry("completeness", "partial".equals(MODE.get()) ? "PARTIAL" : "COMPLETE"),
						Map.entry("page", 0),
						Map.entry("size", 100),
						Map.entry("totalFiles", 1),
						Map.entry("hasMore", false),
						Map.entry("files", List.of(mf))));
				return;
			}
			Map<String, Object> content = new LinkedHashMap<>();
			content.put("repositoryConnectionId", REPO_ID.toString());
			content.put("targetKind", req.path("targetKind").asString());
			content.put("targetRef", req.path("targetRef").asString());
			content.put("headSha", SHA_AFTER);
			content.put("snapshotFingerprint", FINGERPRINT);
			content.put("completeness", "COMPLETE");
			content.put("page", 0);
			content.put("size", 100);
			content.put("totalFiles", 1);
			content.put("hasMore", false);
			content.put("before", Map.of(
					"path", filePath,
					"blobSha", BLOB_BEFORE,
					"byteSize", beforeSize,
					"availability", "AVAILABLE",
					"content", beforeText));
			if (!removedMode) {
				content.put("after", Map.of(
						"path", filePath,
						"blobSha", BLOB_AFTER,
						"byteSize", afterSize,
						"availability", "AVAILABLE",
						"content", afterText));
			}
			ok(exchange, "SOURCE_CONTENT_READ", content);
			return;
		}
		if (path.equals("/internal/v1/documents/source-links/lookup")) {
			boolean removedMode = "removed".equals(MODE.get());
			Map<String, Object> match = new LinkedHashMap<>();
			match.put("sourceLinkId", (removedMode ? LINK_REMOVED : LINK_MODIFIED).toString());
			match.put("documentId", DOC_ID.toString());
			match.put("documentVersionId", DOC_VER_ID.toString());
			match.put("sourcePath", removedMode
					? "src/main/java/com/example/RemovedService.java"
					: "src/main/java/com/example/OrderService.java");
			match.put("symbol", removedMode ? "" : "OrderService.place(String)");
			match.put("sectionRef", "api-overview");
			match.put("sourceSha", SHA_BEFORE);
			match.put("versionState", "PUBLISHED");
			match.put("documentStatus", "ACTIVE");

			ok(exchange, "DOCUMENT_SOURCE_LINKS_MATCHED", Map.of(
					"status", "COMPLETE",
					"repositoryConnectionId", REPO_ID.toString(),
					"page", 0,
					"size", 100,
					"hasMore", false,
					"evaluatedVersionCount", 1L,
					"incompleteVersionCount", 0L,
					"mappingFingerprint", MAPPING_FP,
					"matches", List.of(match)));
			return;
		}
		problem(exchange, 404, "NOT_FOUND");
	}

	private static void ok(HttpExchange exchange, String code, Object data) throws IOException {
		byte[] bytes = JSON.writeValueAsBytes(Map.of("code", code, "message", "ok", "data", data));
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(200, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}

	private static void problem(HttpExchange exchange, int status, String code) throws IOException {
		byte[] bytes = JSON.writeValueAsBytes(Map.of("code", code, "detail", code));
		exchange.getResponseHeaders().add("Content-Type", "application/problem+json");
		exchange.sendResponseHeaders(status, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}
}
