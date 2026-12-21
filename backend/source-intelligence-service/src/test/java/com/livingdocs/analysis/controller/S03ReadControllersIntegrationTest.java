package com.livingdocs.analysis.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.livingdocs.analysis.kafka.C1RepositoryEventDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.kafka.KafkaContainer;

import com.livingdocs.analysis.ast.JavaParseResult.SourceRange;
import com.livingdocs.analysis.entity.AnalysisFindingEntity;
import com.livingdocs.analysis.entity.AnalysisJobEntity;
import com.livingdocs.analysis.entity.DriftEvidenceEntity;
import com.livingdocs.analysis.entity.DriftIssueEntity;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.FindingEvidenceJsonPayload;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.SourceLocatorJsonPayload;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.WitnessJsonPayload;
import com.livingdocs.analysis.repository.AnalysisFindingRepository;
import com.livingdocs.analysis.repository.AnalysisJobRepository;
import com.livingdocs.analysis.repository.DriftEvidenceRepository;
import com.livingdocs.analysis.repository.DriftIssueRepository;
import com.livingdocs.analysis.security.S03TenantContext;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = "springdoc.api-docs.enabled=true")
@ActiveProfiles("db")
@Testcontainers
class S03ReadControllersIntegrationTest {

	static {
		TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
	}

	private static final String ISSUER = "urn:livingdocs:s01";
	private static final String AUDIENCE = "livingdocs-api";
	private static final String SHA_1 = "1".repeat(40);
	private static final String SHA_2 = "2".repeat(40);
	private static final String SHA_3 = "3".repeat(40);

	private static final UUID ACTOR_A = UUID.randomUUID();
	private static final UUID TENANT_A = UUID.randomUUID();
	private static final UUID TENANT_B = UUID.randomUUID();
	private static final UUID WORKSPACE_A = UUID.randomUUID();
	private static final UUID WORKSPACE_B = UUID.randomUUID();
	private static final UUID REPO_A1 = UUID.randomUUID();
	private static final UUID REPO_A2_UNGRANTED = UUID.randomUUID();
	private static final UUID REPO_B1 = UUID.randomUUID();

	private static final JsonMapper JSON = new JsonMapper();
	private static final AtomicReference<String> AUTHZ_MODE = new AtomicReference<>("allow");

	private static RSAKey rsaKey;
	private static HttpServer s01Stub;
	private static Path secretFile;

	private static final String DOCUMENT_TOPIC = "livingdocs.document.events.v1";
	private static final String DOCUMENT_GROUP = "livingdocs.s03.document-events.v1";
	private static final AtomicInteger SOURCE_FAILURES = new AtomicInteger();

	@Container
	static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.2");

	@Container
	static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17")
			.withDatabaseName("livingdocs")
			.withUsername("postgres")
			.withPassword("postgres")
			.withInitScript("s03-test-schema.sql");

	static {
		try {
			rsaKey = new RSAKeyGenerator(2048).keyID("s03-read-test-key").generate();
			secretFile = Files.createTempFile("liv127-read-ctrl-", ".secret");
			Files.writeString(secretFile, "test-s03-secret");
			s01Stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			s01Stub.createContext("/", S03ReadControllersIntegrationTest::handleS01);
			s01Stub.start();
		} catch (Exception ex) {
			throw new ExceptionInInitializerError(ex);
		}
	}

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) throws Exception {
		try (var admin = AdminClient.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
			admin.createTopics(List.of(new NewTopic(C1RepositoryEventDecoder.TOPIC, 1, (short) 1),
					new NewTopic(DOCUMENT_TOPIC, 1, (short) 1))).all().get(20, TimeUnit.SECONDS);
		}
		registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
		registry.add("livingdocs.s03.consumer.enabled", () -> "true");
		String base = "http://127.0.0.1:" + s01Stub.getAddress().getPort();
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
	static void stopStubs() throws IOException {
		if (s01Stub != null) {
			s01Stub.stop(0);
		}
		if (secretFile != null) {
			Files.deleteIfExists(secretFile);
		}
	}

	@LocalServerPort
	int port;

	@Autowired
	io.micrometer.core.instrument.MeterRegistry metrics;

	@Autowired
	S03TenantContext tenantContext;

	@Autowired
	AnalysisJobRepository jobRepository;

	@Autowired
	AnalysisFindingRepository findingRepository;

	@Autowired
	DriftIssueRepository issueRepository;

	@Autowired
	DriftEvidenceRepository evidenceRepository;

	private final HttpClient http = HttpClient.newHttpClient();

	private static UUID jobA1Completed;
	private static UUID jobA1Claimed;
	private static UUID jobB1;
	private static UUID issueA1High;
	private static UUID issueA1Detected;
	private static UUID issueB1;
	private static boolean seeded;

	@BeforeAll
	static void initMode() {
		AUTHZ_MODE.set("allow");
	}

	@BeforeEach
	void seedDatabaseOnce() throws Exception {
		AUTHZ_MODE.set("allow");
		if (seeded) {
			return;
		}
		seeded = true;
		Instant now = Instant.parse("2026-12-11T03:00:00Z");

		jobA1Completed = UUID.randomUUID();
		jobA1Claimed = UUID.randomUUID();
		jobB1 = UUID.randomUUID();
		issueA1High = UUID.randomUUID();
		issueA1Detected = UUID.randomUUID();
		issueB1 = UUID.randomUUID();

		tenantContext.writeInTenant(TENANT_A, () -> {
			AnalysisJobEntity completed = new AnalysisJobEntity(
					jobA1Completed, TENANT_A, WORKSPACE_A, REPO_A1, "ext-a1-done",
					"PULL_REQUEST", "refs/pull/42/head", "REVISION_COMPARISON", SHA_1, SHA_2,
					"manifest-1", "v1:1:1", "COMPLETE", true, "attempt-1", now.plusSeconds(300), now);
			completed.markAppliedCurrent(
					"attempt-1", 10L, "COMPLETE", "ACTIONABLE", "VERIFIED",
					"{\"evaluatedFileCount\":2,\"completeCoverage\":true}",
					"[{\"impactCode\":\"NONE\"}]", now.plusSeconds(5));
			jobRepository.saveAndFlush(completed);

			AnalysisJobEntity claimed = new AnalysisJobEntity(
					jobA1Claimed, TENANT_A, WORKSPACE_A, REPO_A1, "ext-a1-claimed",
					"TRACKED_BRANCH", "refs/heads/main", "INITIAL_ASSESSMENT", null, SHA_2,
					null, "v1:1:1", "PARTIAL", true, "attempt-2", now.plusSeconds(300), now.plusSeconds(10));
			jobRepository.saveAndFlush(claimed);

			DriftIssueEntity highIssue = new DriftIssueEntity(
					issueA1High, TENANT_A, WORKSPACE_A, REPO_A1, "PULL_REQUEST", "refs/pull/42/head",
					UUID.randomUUID(), "3", "secret-binding-id", "secret-claim-id",
					"secret-canonical-subject", "secret-identity-key-1",
					"SIGNATURE", "EVALUATED", "HIGH", "ANALYZED", SHA_2, now.plusSeconds(5));
			highIssue.recordConsistentRevert(SHA_3, now.plusSeconds(20));
			issueRepository.saveAndFlush(highIssue);

			DriftIssueEntity detectedIssue = new DriftIssueEntity(
					issueA1Detected, TENANT_A, WORKSPACE_A, REPO_A1, "TRACKED_BRANCH", "refs/heads/main",
					UUID.randomUUID(), "3", "secret-binding-2", "secret-claim-2",
					"secret-subject-2", "secret-identity-key-2",
					null, "SEVERITY_NOT_EVALUATED", null, "DETECTED", SHA_2, now.plusSeconds(15));
			issueRepository.saveAndFlush(detectedIssue);

			UUID actionableId = UUID.randomUUID();
			String actionablePayload = JSON.writeValueAsString(new FindingEvidenceJsonPayload(
					"m5-finding-evidence-v1",
					actionableId.toString(),
					"EVALUATED",
					"ACTIONABLE",
					"SIGNATURE",
					"EVALUATED",
					"HIGH",
					null,
					"SUPPORTED_BY_INITIAL_EVIDENCE",
					"SIGNATURE_CHANGED",
					"INITIAL_EVIDENCE_ADMITTED",
					"VERIFIED",
					List.of(new WitnessJsonPayload(
							"w-1",
							"VERIFIED",
							List.of("SIGNATURE_CHANGED"),
							List.of(new SourceLocatorJsonPayload(
									REPO_A1.toString(), "AFTER", SHA_2,
									"src/main/java/com/example/OrderService.java",
									"PRESENT", "AST_DECLARATION",
									"OrderService.place(String)", "DECLARATION", null,
									List.of(new SourceRange(40, 1, 58, 2)))),
							null, null, null))));
			AnalysisFindingEntity actionable = new AnalysisFindingEntity(
					actionableId, TENANT_A, jobA1Completed, "det-key-1",
					"EVALUATED", "ACTIONABLE", "SIGNATURE", "EVALUATED", "HIGH", null,
					"SUPPORTED_BY_INITIAL_EVIDENCE", "SIGNATURE_CHANGED", "INITIAL_EVIDENCE_ADMITTED",
					"VERIFIED", "m5-finding-evidence-v1", actionablePayload, now.plusSeconds(5));
			actionable.linkToIssue(issueA1High, now.plusSeconds(5));
			findingRepository.saveAndFlush(actionable);

			UUID noImpactId = UUID.randomUUID();
			String noImpactPayload = JSON.writeValueAsString(new FindingEvidenceJsonPayload(
					"m5-finding-evidence-v1",
					noImpactId.toString(),
					"EVALUATED",
					"NO_IMPACT",
					null,
					"SEVERITY_NOT_EVALUATED",
					null,
					null,
					"NOT_APPLICABLE",
					"WHITESPACE_ONLY_CHANGE",
					"NO_IMPACT_RECORDED",
					"VERIFIED",
					List.of(new WitnessJsonPayload(
							"w-2",
							"VERIFIED",
							List.of("WHITESPACE_ONLY_CHANGE"),
							List.of(new SourceLocatorJsonPayload(
									REPO_A1.toString(), "AFTER", SHA_2,
									"src/main/java/com/example/OrderService.java",
									"PRESENT", "RAW_FILE", null, null, null, List.of())),
							null, null, null))));
			AnalysisFindingEntity noImpact = new AnalysisFindingEntity(
					noImpactId, TENANT_A, jobA1Completed, "det-key-2",
					"EVALUATED", "NO_IMPACT", null, "SEVERITY_NOT_EVALUATED", null, null,
					"NOT_APPLICABLE", "WHITESPACE_ONLY_CHANGE", "NO_IMPACT_RECORDED",
					"VERIFIED", "m5-finding-evidence-v1", noImpactPayload, now.plusSeconds(5));
			findingRepository.saveAndFlush(noImpact);

			evidenceRepository.saveAndFlush(new DriftEvidenceEntity(
					UUID.randomUUID(), TENANT_A, issueA1High, actionableId,
					"MISMATCH_ANALYZED", SHA_2, "3", SHA_1, "c".repeat(64),
					now.plusSeconds(5), now.plusSeconds(5)));
			evidenceRepository.saveAndFlush(new DriftEvidenceEntity(
					UUID.randomUUID(), TENANT_A, issueA1High, actionableId,
					"CONSISTENCY_REVERTED", SHA_3, "3", SHA_1, "d".repeat(64),
					now.plusSeconds(20), now.plusSeconds(20)));
			return null;
		});

		tenantContext.writeInTenant(TENANT_B, () -> {
			jobRepository.saveAndFlush(new AnalysisJobEntity(
					jobB1, TENANT_B, WORKSPACE_B, REPO_B1, "ext-b1",
					"TRACKED_BRANCH", "refs/heads/main", "INITIAL_ASSESSMENT", null, SHA_1,
					null, "v1:1:1", "COMPLETE", true, "attempt-b1", now.plusSeconds(300), now));
			issueRepository.saveAndFlush(new DriftIssueEntity(
					issueB1, TENANT_B, WORKSPACE_B, REPO_B1, "TRACKED_BRANCH", "refs/heads/main",
					UUID.randomUUID(), "1", "b-bind", "b-claim", "b-sub", "b-key",
					"REFERENTIAL", "EVALUATED", "MEDIUM", "ANALYZED", SHA_1, now));
			return null;
		});
	}

	@Test
	void servesAllSixReadEndpointsWithNoStoreHeadersAndRedaction() throws Exception {
		String token = signUserToken(ACTOR_A);

		// API-078
		var jobResp = get("/api/v1/analysis-jobs/" + jobA1Completed, token);
		assertThat(jobResp.statusCode()).isEqualTo(200);
		assertThat(jobResp.headers().firstValue("Cache-Control")).contains("no-store");
		assertThat(jobResp.headers().firstValue("X-Correlation-ID")).contains("test-corr-1");
		JsonNode jobJson = JSON.readTree(jobResp.body());
		assertThat(jobJson.path("code").asString()).isEqualTo("ANALYSIS_JOB_LOADED");
		assertThat(jobJson.path("data").path("jobId").asString()).isEqualTo(jobA1Completed.toString());
		assertThat(jobJson.path("data").path("repositoryId").asString()).isEqualTo(REPO_A1.toString());
		assertThat(jobJson.path("data").path("status").asString()).isEqualTo("COMPLETED");
		assertThat(jobResp.body()).doesNotContain("currentAttemptId", "leaseExpiresAt", "externalJobKey", "rowVersion");

		// API-079 with filter & size clamping
		var jobsPageResp = get("/api/v1/repositories/" + REPO_A1 + "/analysis-jobs?page=0&size=500&status=CLAIMED", token);
		assertThat(jobsPageResp.statusCode()).isEqualTo(200);
		JsonNode jobsPage = JSON.readTree(jobsPageResp.body());
		assertThat(jobsPage.path("code").asString()).isEqualTo("ANALYSIS_JOBS_LOADED");
		assertThat(jobsPage.path("data").path("size").asInt()).isEqualTo(100);
		assertThat(jobsPage.path("data").path("totalElements").asLong()).isEqualTo(1L);
		assertThat(jobsPage.path("data").path("items").get(0).path("jobId").asString()).isEqualTo(jobA1Claimed.toString());

		// API-081 including NO_IMPACT finding
		var jobEvidenceResp = get("/api/v1/analysis-jobs/" + jobA1Completed + "/evidence", token);
		assertThat(jobEvidenceResp.statusCode()).isEqualTo(200);
		JsonNode jobEv = JSON.readTree(jobEvidenceResp.body());
		assertThat(jobEv.path("code").asString()).isEqualTo("ANALYSIS_JOB_EVIDENCE_LOADED");
		assertThat(jobEv.path("data").path("items").size()).isEqualTo(2);
		assertThat(jobEv.path("data").path("items").get(0).path("impactOutcome").asString()).isEqualTo("ACTIONABLE");
		assertThat(jobEv.path("data").path("items").get(0).path("location").path("startLine").asInt()).isEqualTo(40);
		assertThat(jobEv.path("data").path("items").get(1).path("impactOutcome").asString()).isEqualTo("NO_IMPACT");
		assertThat(jobEv.path("data").path("items").get(1).path("driftIssueId").isNull()).isTrue();

		// API-082 with filters
		var issuesResp = get("/api/v1/repositories/" + REPO_A1 + "/drift-issues?state=ANALYZED&severity=HIGH&targetKind=PULL_REQUEST", token);
		assertThat(issuesResp.statusCode()).isEqualTo(200);
		JsonNode issues = JSON.readTree(issuesResp.body());
		assertThat(issues.path("code").asString()).isEqualTo("DRIFT_ISSUES_LOADED");
		assertThat(issues.path("data").path("totalElements").asLong()).isEqualTo(1L);
		assertThat(issues.path("data").path("items").get(0).path("driftIssueId").asString()).isEqualTo(issueA1High.toString());
		assertThat(issues.path("data").path("items").get(0).path("revertObserved").asBoolean()).isTrue();
		assertThat(issuesResp.body()).doesNotContain("secret-binding-id", "secret-claim-id", "secret-canonical-subject", "secret-identity-key", "rowVersion");

		// API-083
		var issueResp = get("/api/v1/drift-issues/" + issueA1High, token);
		assertThat(issueResp.statusCode()).isEqualTo(200);
		assertThat(JSON.readTree(issueResp.body()).path("data").path("lastConsistentSha").asString()).isEqualTo(SHA_3);
		assertThat(issueResp.body()).doesNotContain("bindingId", "claimId", "canonicalSubjectKey", "issueIdentityKey", "rowVersion");

		// API-085
		var issueEvResp = get("/api/v1/drift-issues/" + issueA1High + "/evidence", token);
		assertThat(issueEvResp.statusCode()).isEqualTo(200);
		JsonNode issueEv = JSON.readTree(issueEvResp.body());
		assertThat(issueEv.path("code").asString()).isEqualTo("DRIFT_EVIDENCE_LOADED");
		assertThat(issueEv.path("data").path("items").size()).isEqualTo(2);
		assertThat(issueEv.path("data").path("items").get(0).path("observationKind").asString()).isEqualTo("CONSISTENCY_REVERTED");
		assertThat(issueEv.path("data").path("items").get(1).path("observationKind").asString()).isEqualTo("MISMATCH_ANALYZED");
	}

	@Test
	void enforcesUnauthenticatedCrossTenantDenyIndistinguishabilityAndFailClosedS01() throws Exception {
		String token = signUserToken(ACTOR_A);

		// Missing token -> 401 with WWW-Authenticate: Bearer
		var unauth = get("/api/v1/analysis-jobs/" + jobA1Completed, null);
		assertThat(unauth.statusCode()).isEqualTo(401);
		assertThat(unauth.headers().firstValue("WWW-Authenticate")).contains("Bearer");

		// Invalid query param -> 400 problem+json
		var badFilter = get("/api/v1/repositories/" + REPO_A1 + "/analysis-jobs?status=UNKNOWN_STATUS", token);
		assertThat(badFilter.statusCode()).isEqualTo(400);
		assertThat(badFilter.headers().firstValue("Content-Type").orElse("")).contains("application/problem+json");

		// Cross-tenant job / issue -> 404 (not 403, no existence leakage)
		assertThat(get("/api/v1/analysis-jobs/" + jobB1, token).statusCode()).isEqualTo(404);
		assertThat(get("/api/v1/drift-issues/" + issueB1, token).statusCode()).isEqualTo(404);
		assertThat(get("/api/v1/repositories/" + REPO_A2_UNGRANTED + "/analysis-jobs", token).statusCode()).isEqualTo(404);

		// S01 API-039 DENY -> 404 indistinguishable
		AUTHZ_MODE.set("deny");
		assertThat(get("/api/v1/analysis-jobs/" + jobA1Completed, token).statusCode()).isEqualTo(404);
		assertThat(get("/api/v1/drift-issues/" + issueA1High, token).statusCode()).isEqualTo(404);

		// S01 503 -> 503 AUTHORIZATION_SERVICE_UNAVAILABLE
		AUTHZ_MODE.set("unavailable");
		var s01Down = get("/api/v1/analysis-jobs/" + jobA1Completed, token);
		assertThat(s01Down.statusCode()).isEqualTo(503);
		assertThat(JSON.readTree(s01Down.body()).path("code").asString()).isEqualTo("AUTHORIZATION_SERVICE_UNAVAILABLE");

		// Health public; /v3/api-docs authenticated
		AUTHZ_MODE.set("allow");
		assertThat(get("/actuator/health", null).statusCode()).isEqualTo(200);
		assertThat(get("/v3/api-docs", null).statusCode()).isEqualTo(401);
		var document = get("/v3/api-docs", token);
		assertThat(document.statusCode()).isEqualTo(200);
		var openApi = JSON.readTree(document.body());
		assertThat(responseData(openApi, "/api/v1/analysis-jobs/{jobId}").has("aiWorkflow")).isTrue();
		assertThat(responseData(openApi, "/api/v1/analysis-jobs/{jobId}/evidence").has("aiWorkflow")).isTrue();
		assertThat(responseData(openApi, "/api/v1/repositories/{repositoryId}/analysis-jobs").has("page")).isTrue();
	}

	private static JsonNode responseData(JsonNode api, String path) {
		var schema = api.path("paths").path(path).path("get").path("responses")
				.path("200").path("content").path("application/json").path("schema");
		var envelope = dereference(api, schema);
		return dereference(api, envelope.path("properties").path("data")).path("properties");
	}

	private static JsonNode dereference(JsonNode api, JsonNode schema) {
		String reference = schema.path("$ref").asString("");
		return reference.isEmpty() ? schema
				: api.path("components").path("schemas").path(reference.substring(reference.lastIndexOf('/') + 1));
	}

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void documentPublishedRetriesDeduplicatesAndResolvesOnlyCoveredCurrentIssues() throws Exception {
		UUID document = UUID.randomUUID();
		UUID issue = openIssue(document, "FILE:src/Order.java");
		UUID unrelated = openIssue(document, "FILE:src/Other.java");
		UUID unverified = openIssue(document, "Order.place()");
		var admin = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
				POSTGRES.getPassword()));
		var body = JSON.createObjectNode();
		body.put("eventType", "DOCUMENT_PUBLISHED").put("schemaVersion", "1.0")
				.put("occurredAt", Instant.now().toString()).put("publishedAt", Instant.now().toString())
				.put("correlationId", "liv-131-publish").put("tenantId", TENANT_A.toString())
				.put("workspaceId", WORKSPACE_A.toString()).put("repositoryConnectionId", REPO_A1.toString())
				.put("documentId", document.toString()).put("documentVersionId", UUID.randomUUID().toString())
				.put("documentVersion", 3).put("targetKind", "PULL_REQUEST").put("targetRef", "refs/pull/42/head")
				.put("eventId", UUID.randomUUID().toString()).put("aggregateRevision", 5).put("boundSourceSha", SHA_1);
		body.putArray("sourceLinks").addObject().put("sourceLinkId", UUID.randomUUID().toString())
				.put("sourcePath", "src/Order.java");
		byte[] key = ("v1:" + C1RepositoryEventDecoder.sha256(JSON.writeValueAsBytes(
				List.of(TENANT_A, WORKSPACE_A, REPO_A1, document)))).getBytes(StandardCharsets.UTF_8);
		try (var producer = new KafkaProducer<byte[], byte[]>(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()),
				new ByteArraySerializer(), new ByteArraySerializer())) {
			// A malformed record must not block the next message on the same partition.
			send(producer, key, "{}".getBytes(StandardCharsets.UTF_8));
			send(producer, key, JSON.writeValueAsBytes(body));
			awaitOutcome(document, 5, "STALE");
			assertThat(issueState(issue)).isEqualTo("DETECTED");
			body.put("eventId", UUID.randomUUID().toString()).put("aggregateRevision", 4).put("boundSourceSha", SHA_2);
			send(producer, key, JSON.writeValueAsBytes(body));
			awaitOutcome(document, 4, "OUT_OF_ORDER");
			assertThat(issueState(issue)).isEqualTo("DETECTED");
			AUTHZ_MODE.set("source-down");
			body.put("eventId", UUID.randomUUID().toString()).put("aggregateRevision", 6);
			byte[] payload = JSON.writeValueAsBytes(body);
			long blockedOffset = send(producer, key, payload);
			var partition = new org.apache.kafka.common.TopicPartition(DOCUMENT_TOPIC, 0);
			try (var kafka = AdminClient.create(Map.of("bootstrap.servers", KAFKA.getBootstrapServers()))) {
				long followingOffset = send(producer, key, JSON.writeValueAsBytes(body.deepCopy()
						.put("eventId", UUID.randomUUID().toString()).put("aggregateRevision", 7)));
				try {
					await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
							assertThat(metrics.counter("livingdocs.s03.kafka.admission.retries",
									"topic", DOCUMENT_TOPIC, "partition", "0").count()).isGreaterThanOrEqualTo(2));
					assertThat(SOURCE_FAILURES.get()).isGreaterThan(0);
					assertThat(committedOffset(kafka, partition)).isEqualTo(blockedOffset);
					assertThat(issueState(issue)).isEqualTo("DETECTED");
					assertThat(outcomes(document, 6)).isEmpty();
					assertThat(outcomes(document, 7)).isEmpty();
				} finally {
					AUTHZ_MODE.set("allow");
				}
				awaitOutcome(document, 6, "PASS");
				await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
						assertThat(committedOffset(kafka, partition)).isEqualTo(followingOffset + 1));
				assertThat(outcomes(document, 7)).hasSize(1);
			}
			send(producer, key, payload);
			send(producer, key, JSON.writeValueAsBytes(body.put("documentVersion", 4)));
			await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(admin.queryForList(
					"SELECT error_code FROM intelligence.document_event_quarantine ORDER BY record_offset", String.class))
					.containsExactly("SCHEMA", "EVENT_ID_CONFLICT"));
		}
		assertThat(issueState(issue)).isEqualTo("RESOLVED");
		assertThat(issueState(unrelated)).isEqualTo("DETECTED");
		assertThat(issueState(unverified)).isEqualTo("DETECTED");
		assertThat(tenantContext.readInTenant(TENANT_B, () -> jdbc.queryForObject(
				"SELECT count(*) FROM intelligence.document_event_inbox WHERE tenant_id=?", Integer.class, TENANT_A)))
				.isZero();
		var response = get("/api/v1/drift-issues/" + issue + "/evidence", signUserToken(ACTOR_A));
		assertThat(response.statusCode()).isEqualTo(200);
		var items = JSON.readTree(response.body()).path("data").path("items");
		assertThat(items.size()).isOne();
		assertThat(items.get(0).path("findingId").isNull()).isTrue();
		assertThat(items.get(0).path("impactOutcome").asString()).isEqualTo("RESOLVED");
		assertThat(items.get(0).path("evidenceStatus").asString()).isEqualTo("VERIFIED");
		assertThat(items.get(0).path("primaryReason").asString()).isEqualTo("DOCUMENT_PUBLISHED_RESOLVED");
	}

	private static long send(KafkaProducer<byte[], byte[]> producer, byte[] key, byte[] payload) throws Exception {
		return producer.send(new ProducerRecord<>(DOCUMENT_TOPIC, key, payload)).get(15, TimeUnit.SECONDS).offset();
	}

	private static long committedOffset(AdminClient kafka, org.apache.kafka.common.TopicPartition partition)
			throws Exception {
		return kafka.listConsumerGroupOffsets(DOCUMENT_GROUP).partitionsToOffsetAndMetadata()
				.get(5, TimeUnit.SECONDS).get(partition).offset();
	}

	private UUID openIssue(UUID document, String subject) {
		UUID id = UUID.randomUUID();
		return tenantContext.writeInTenant(TENANT_A, () -> issueRepository.saveAndFlush(new DriftIssueEntity(
				id, TENANT_A, WORKSPACE_A, REPO_A1, "PULL_REQUEST", "refs/pull/42/head", document, "2",
				UUID.randomUUID().toString(), "claim", subject, "key-" + id, null,
				"SEVERITY_NOT_EVALUATED", null, "DETECTED", SHA_2, Instant.now().minusSeconds(10))).getDriftIssueId());
	}

	private String issueState(UUID id) {
		return tenantContext.readInTenant(TENANT_A, () -> issueRepository.findScopedByIssueId(TENANT_A, id)
				.orElseThrow().getState());
	}

	private List<String> outcomes(UUID document, long revision) {
		return tenantContext.readInTenant(TENANT_A, () -> jdbc.queryForList("""
				SELECT resolution_outcome FROM intelligence.document_event_inbox
				WHERE document_id = ? AND aggregate_revision = ?
				""", String.class, document, revision));
	}

	private void awaitOutcome(UUID document, long revision, String outcome) {
		await().atMost(Duration.ofSeconds(30)).untilAsserted(() ->
				assertThat(outcomes(document, revision)).containsExactly(outcome));
	}

	private HttpResponse<String> get(String path, String token) throws Exception {
		HttpRequest.Builder req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
				.header("X-Correlation-ID", "test-corr-1")
				.GET();
		if (token != null) {
			req.header("Authorization", "Bearer " + token);
		}
		return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
	}

	private static String signUserToken(UUID subject) throws Exception {
		Instant now = Instant.now();
		JWTClaimsSet claims = new JWTClaimsSet.Builder()
				.issuer(ISSUER)
				.audience(AUDIENCE)
				.subject(subject.toString())
				.issueTime(Date.from(now))
				.expirationTime(Date.from(now.plusSeconds(300)))
				.build();
		SignedJWT signed = new SignedJWT(
				new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(rsaKey.getKeyID()).type(JOSEObjectType.JWT).build(),
				claims);
		signed.sign(new RSASSASigner(rsaKey.toPrivateKey()));
		return signed.serialize();
	}

	private static void handleS01(HttpExchange exchange) throws IOException {
		String path = exchange.getRequestURI().getPath();
		if (path.equals("/.well-known/jwks.json")) {
			byte[] bytes = new JWKSet(rsaKey.toPublicJWK()).toString().getBytes();
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.sendResponseHeaders(200, bytes.length);
			exchange.getResponseBody().write(bytes);
			exchange.close();
			return;
		}
		if ("unavailable".equals(AUTHZ_MODE.get())) {
			problem(exchange, 503, "AUTHORITY_UNAVAILABLE");
			return;
		}
		if (path.equals("/api/v1/users/me/access-context")) {
			Map<String, Object> data = new LinkedHashMap<>();
			data.put("identityId", ACTOR_A.toString());
			data.put("tenantId", TENANT_A.toString());
			data.put("tenantRoles", List.of());
			data.put("tenantPermissions", List.of());
			data.put("authzRevision", 19L);
			data.put("evaluatedAt", Instant.now().toString());
			data.put("workspaceGrants", List.of(Map.of(
					"workspaceId", WORKSPACE_A.toString(),
					"roles", List.of("DEVELOPER"),
					"permissions", List.of("ANALYSIS_READ", "DRIFT_READ"),
					"repositoryIds", List.of(REPO_A1.toString()))));
			ok(exchange, "ACCESS_CONTEXT_LOADED", data);
			return;
		}
		if (path.equals("/internal/v1/auth/service-tokens")) {
			ok(exchange, "SERVICE_TOKEN_ISSUED", Map.of(
					"accessToken", "svc-assertion",
					"tokenType", "Bearer",
					"expiresIn", 60));
			return;
		}
		if (path.equals("/internal/v1/source/resolve") || path.equals("/internal/v1/source/validate")) {
			if ("source-down".equals(AUTHZ_MODE.get())) {
				SOURCE_FAILURES.incrementAndGet();
				problem(exchange, 503, "SOURCE_UNAVAILABLE");
				return;
			}
			var data = new LinkedHashMap<String, Object>();
			data.put("tenantId", TENANT_A);
			data.put("workspaceId", WORKSPACE_A);
			data.put("repositoryConnectionId", REPO_A1);
			data.put("configRevision", "v1:1:1");
			data.put("targetKind", "PR");
			data.put("targetRef", "42");
			data.put("targetState", "PRESENT");
			data.put("resolvedSha", SHA_2);
			data.put("validationStatus", "PASS");
			data.put("reason", "CURRENT");
			data.put("validationId", UUID.randomUUID());
			data.put("validatedHeadSha", SHA_2);
			data.put("sourceRevision", "42");
			data.put("checkedAt", Instant.now().toString());
			data.put("expiresAt", Instant.now().plusSeconds(60).toString());
			ok(exchange, path.endsWith("/resolve") ? "SOURCE_RESOLVED" : "SOURCE_VALIDATED", data);
			return;
		}
		if (path.equals("/internal/v1/authorization/evaluate")) {
			JsonNode req = JSON.readTree(exchange.getRequestBody().readAllBytes());
			boolean deny = "deny".equals(AUTHZ_MODE.get());
			Map<String, Object> data = new LinkedHashMap<>();
			data.put("decisionId", UUID.randomUUID().toString());
			data.put("decision", deny ? "DENY" : "ALLOW");
			data.put("reasonCode", deny ? "NOT_AUTHORIZED" : null);
			data.put("action", req.path("action").asString());
			data.put("tenantId", req.path("tenantId").asString());
			data.put("workspaceId", req.path("workspaceId").asString());
			data.put("repositoryConnectionId", req.path("repositoryConnectionId").asString());
			data.put("authzRevision", 19L);
			data.put("evaluatedAt", Instant.now().toString());
			ok(exchange, "AUTHORIZATION_EVALUATED", data);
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
