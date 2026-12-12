package com.livingdocs.analysis.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.livingdocs.analysis.client.C2SnapshotClient;
import com.livingdocs.analysis.config.C2Properties;
import com.livingdocs.analysis.exception.S03ApiException;
import com.livingdocs.analysis.exception.S03ErrorCode;
import com.livingdocs.analysis.mapper.C2RequestMapper;
import com.livingdocs.analysis.port.ScopeAuthorizationPort.AuthorizationDecision;
import com.livingdocs.analysis.port.ScopeAuthorizationPort.DecisionStatus;
import com.livingdocs.analysis.port.ScopeAuthorizationPort.UserScopeRequest;
import com.livingdocs.analysis.port.ScopeAuthorizationPort.WorkerScopeRequest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class S01ScopeAuthorizationAdapterIntegrationTest {

	private static final Instant FIXED_NOW = Instant.parse("2026-12-11T12:00:00Z");

	private final UUID identityId = UUID.randomUUID();
	private final UUID tenantId = UUID.randomUUID();
	private final UUID workspaceId = UUID.randomUUID();
	private final UUID repoId = UUID.randomUUID();
	private final JsonMapper json = new JsonMapper();
	private final AtomicReference<JsonNode> lastTokenRequest = new AtomicReference<>();
	private final AtomicReference<String> lastAssertionHeader = new AtomicReference<>();
	private final AtomicReference<String> lastAuthHeader = new AtomicReference<>();
	private final AtomicReference<String> lastCorrelationHeader = new AtomicReference<>();

	private HttpServer server;
	private Path secretFile;
	private S01ScopeAuthorizationAdapter adapter;
	private S01UserAccessContextClient accessContextClient;
	private String scenario = "allow";

	@BeforeEach
	void setUp() throws Exception {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", this::handle);
		server.start();
		secretFile = Files.createTempFile("liv127-s01-adapter-", ".secret");
		Files.writeString(secretFile, "test-secret");
		URI base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
		C2Properties props = new C2Properties();
		props.setIdentityBaseUrl(base);
		props.setRepositoryBaseUrl(base);
		props.setDocumentBaseUrl(base);
		props.setSecretPath(secretFile);
		props.setAllowInsecureLoopback(true);
		props.setTimeout(Duration.ofSeconds(5));
		props.setMaxPages(10);
		C2SnapshotClient client = new C2SnapshotClient(props, Mappers.getMapper(C2RequestMapper.class));
		Clock fixed = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
		adapter = new S01ScopeAuthorizationAdapter(client, json, fixed);
		accessContextClient = new S01UserAccessContextClient(props, json, fixed);
	}

	@AfterEach
	void tearDown() throws Exception {
		server.stop(0);
		Files.deleteIfExists(secretFile);
	}

	@Test
	void evaluatesUserScopeWithActorTokenHashAndServiceAssertion() throws Exception {
		String userJwt = "user.jwt.token";
		String expectedSha = HexFormat.of().formatHex(
				MessageDigest.getInstance("SHA-256").digest(userJwt.getBytes(StandardCharsets.US_ASCII)));

		scenario = "allow";
		AuthorizationDecision allow = adapter.verifyUserScope(new UserScopeRequest(
				identityId, tenantId, workspaceId, repoId, "ANALYSIS_READ",
				Optional.of(userJwt), Optional.of("corr-123")));

		assertThat(allow.isAuthorized()).isTrue();
		assertThat(allow.authzRevision()).contains(19L);
		assertThat(lastTokenRequest.get().path("actorTokenSha256").asString()).isEqualTo(expectedSha);
		assertThat(lastTokenRequest.get().path("operation").asString()).isEqualTo("authorization:evaluate");
		assertThat(lastAuthHeader.get()).isEqualTo("Bearer " + userJwt);
		assertThat(lastAssertionHeader.get()).isEqualTo("Bearer svc-authz-assertion");
		assertThat(lastCorrelationHeader.get()).isEqualTo("corr-123");

		scenario = "deny";
		AuthorizationDecision deny = adapter.verifyUserScope(new UserScopeRequest(
				identityId, tenantId, workspaceId, repoId, "DRIFT_READ",
				Optional.of(userJwt), Optional.empty()));
		assertThat(deny.status()).isEqualTo(DecisionStatus.DENIED);
		assertThat(deny.denyReasonCode()).contains("NOT_AUTHORIZED");

		scenario = "unauthenticated";
		AuthorizationDecision unauth = adapter.verifyUserScope(new UserScopeRequest(
				identityId, tenantId, workspaceId, repoId, "DRIFT_READ",
				Optional.of(userJwt), Optional.empty()));
		assertThat(unauth.status()).isEqualTo(DecisionStatus.DENIED);
		assertThat(unauth.denyReasonCode()).contains("UNAUTHENTICATED");

		scenario = "stale_evaluated_at";
		AuthorizationDecision stale = adapter.verifyUserScope(new UserScopeRequest(
				identityId, tenantId, workspaceId, repoId, "ANALYSIS_READ",
				Optional.of(userJwt), Optional.empty()));
		assertThat(stale.status()).isEqualTo(DecisionStatus.UNAVAILABLE);

		scenario = "echo_mismatch";
		AuthorizationDecision mismatch = adapter.verifyUserScope(new UserScopeRequest(
				identityId, tenantId, workspaceId, repoId, "ANALYSIS_READ",
				Optional.of(userJwt), Optional.empty()));
		assertThat(mismatch.status()).isEqualTo(DecisionStatus.UNAVAILABLE);

		scenario = "unavailable";
		AuthorizationDecision down = adapter.verifyUserScope(new UserScopeRequest(
				identityId, tenantId, workspaceId, repoId, "ANALYSIS_READ",
				Optional.of(userJwt), Optional.empty()));
		assertThat(down.status()).isEqualTo(DecisionStatus.UNAVAILABLE);
	}

	@Test
	void validatesUserAccessContextSnapshotFreshnessAndIdentity() {
		scenario = "ctx_ok";
		var snap = accessContextClient.read(identityId, "user.jwt", "corr-ctx");
		assertThat(snap.tenantId()).isEqualTo(tenantId);
		assertThat(snap.authzRevision()).isEqualTo(19L);
		assertThat(snap.workspaceGrants().get(workspaceId).permissions()).contains("ANALYSIS_READ", "DRIFT_READ");
		assertThat(snap.workspaceGrants().get(workspaceId).repositoryIds()).containsExactly(repoId);

		scenario = "ctx_identity_mismatch";
		assertThatThrownBy(() -> accessContextClient.read(identityId, "user.jwt", "corr-ctx"))
				.isInstanceOf(S03ApiException.class)
				.extracting("errorCode").isEqualTo(S03ErrorCode.AUTHORIZATION_SERVICE_UNAVAILABLE);

		scenario = "ctx_stale";
		assertThatThrownBy(() -> accessContextClient.read(identityId, "user.jwt", "corr-ctx"))
				.isInstanceOf(S03ApiException.class)
				.extracting("errorCode").isEqualTo(S03ErrorCode.AUTHORIZATION_SERVICE_UNAVAILABLE);

		scenario = "ctx_unauthenticated";
		assertThatThrownBy(() -> accessContextClient.read(identityId, "user.jwt", "corr-ctx"))
				.isInstanceOf(S03ApiException.class)
				.extracting("errorCode").isEqualTo(S03ErrorCode.UNAUTHENTICATED);

		scenario = "ctx_inactive";
		var empty = accessContextClient.read(identityId, "user.jwt", "corr-ctx");
		assertThat(empty.tenantId()).isNull();
	}

	@Test
	void validatesWorkerScopeFailClosed() {
		AuthorizationDecision valid = adapter.verifyWorkerScope(new WorkerScopeRequest(
				"workload:s03", tenantId, workspaceId, repoId, "job-1", "attempt-1", Set.of("s03:analysis:execute"), UUID.randomUUID()));
		assertThat(valid.status()).isEqualTo(DecisionStatus.UNAVAILABLE);

		AuthorizationDecision invalidPrincipal = adapter.verifyWorkerScope(new WorkerScopeRequest(
				"anonymous", tenantId, workspaceId, repoId, "job-1", "attempt-1", Set.of("s03:analysis:execute")));
		assertThat(invalidPrincipal.status()).isEqualTo(DecisionStatus.DENIED);

		AuthorizationDecision missingCap = adapter.verifyWorkerScope(new WorkerScopeRequest(
				"workload:s03", tenantId, workspaceId, repoId, "job-1", "attempt-1", Set.of("other")));
		assertThat(missingCap.status()).isEqualTo(DecisionStatus.DENIED);
	}

	private void handle(HttpExchange exchange) throws IOException {
		lastCorrelationHeader.set(exchange.getRequestHeaders().getFirst("X-Correlation-ID"));
		String path = exchange.getRequestURI().getPath();
		if (path.equals("/internal/v1/auth/service-tokens")) {
			JsonNode req = json.readTree(exchange.getRequestBody().readAllBytes());
			lastTokenRequest.set(req);
			ok(exchange, "SERVICE_TOKEN_ISSUED", Map.of(
					"accessToken", "svc-authz-assertion",
					"tokenType", "Bearer",
					"expiresIn", 60));
			return;
		}
		if (path.equals("/internal/v1/authorization/evaluate")) {
			lastAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));
			lastAssertionHeader.set(exchange.getRequestHeaders().getFirst("X-LD-Service-Assertion"));
			JsonNode req = json.readTree(exchange.getRequestBody().readAllBytes());
			if (scenario.equals("unauthenticated")) {
				problem(exchange, 401, "UNAUTHENTICATED");
				return;
			}
			if (scenario.equals("unavailable")) {
				problem(exchange, 503, "AUTHORITY_UNAVAILABLE");
				return;
			}
			Instant evalAt = scenario.equals("stale_evaluated_at") ? FIXED_NOW.minusSeconds(20) : FIXED_NOW;
			String decision = scenario.equals("deny") ? "DENY" : "ALLOW";
			Map<String, Object> data = new LinkedHashMap<>();
			data.put("decisionId", UUID.randomUUID().toString());
			data.put("decision", decision);
			data.put("reasonCode", scenario.equals("deny") ? "NOT_AUTHORIZED" : null);
			data.put("action", scenario.equals("echo_mismatch") ? "DRIFT_DISMISS" : req.path("action").asString());
			data.put("tenantId", tenantId.toString());
			data.put("workspaceId", workspaceId.toString());
			data.put("repositoryConnectionId", repoId.toString());
			data.put("authzRevision", 19L);
			data.put("evaluatedAt", evalAt.toString());
			ok(exchange, "AUTHORIZATION_EVALUATED", data);
			return;
		}
		if (path.equals("/api/v1/users/me/access-context")) {
			if (scenario.equals("ctx_unauthenticated")) {
				problem(exchange, 401, "UNAUTHENTICATED");
				return;
			}
			if (scenario.equals("ctx_inactive")) {
				problem(exchange, 403, "IDENTITY_INACTIVE");
				return;
			}
			Instant evalAt = scenario.equals("ctx_stale") ? FIXED_NOW.minusSeconds(120) : FIXED_NOW;
			UUID returnedId = scenario.equals("ctx_identity_mismatch") ? UUID.randomUUID() : identityId;
			Map<String, Object> data = new LinkedHashMap<>();
			data.put("identityId", returnedId.toString());
			data.put("tenantId", tenantId.toString());
			data.put("tenantRoles", List.of());
			data.put("tenantPermissions", List.of());
			data.put("authzRevision", 19L);
			data.put("evaluatedAt", evalAt.toString());
			data.put("workspaceGrants", List.of(Map.of(
					"workspaceId", workspaceId.toString(),
					"roles", List.of("DEVELOPER"),
					"permissions", List.of("ANALYSIS_READ", "DRIFT_READ"),
					"repositoryIds", List.of(repoId.toString()))));
			ok(exchange, "ACCESS_CONTEXT_LOADED", data);
			return;
		}
		problem(exchange, 404, "NOT_FOUND");
	}

	private void ok(HttpExchange exchange, String code, Object data) throws IOException {
		byte[] bytes = json.writeValueAsBytes(Map.of("code", code, "message", "ok", "data", data));
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.sendResponseHeaders(200, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}

	private void problem(HttpExchange exchange, int status, String code) throws IOException {
		byte[] bytes = json.writeValueAsBytes(Map.of("code", code, "detail", code));
		exchange.getResponseHeaders().add("Content-Type", "application/problem+json");
		exchange.sendResponseHeaders(status, bytes.length);
		exchange.getResponseBody().write(bytes);
		exchange.close();
	}
}
