package com.livingdocs.analysis.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import com.livingdocs.analysis.ast.JavaParseResult.Kind;
import com.livingdocs.analysis.ast.JavaParseResult.SymbolKey;
import com.livingdocs.analysis.ast.JavaParseResult.SyntacticTypeKey;
import com.livingdocs.analysis.ast.JavaStructuralRepresentation;
import com.livingdocs.analysis.client.C2SnapshotClient;
import com.livingdocs.analysis.config.C2Properties;
import com.livingdocs.analysis.diff.StructuralDiff.SideRole;
import com.livingdocs.analysis.diff.StructuralDiffInput.Intent;
import com.livingdocs.analysis.impact.ImpactClassifier.AssessmentContext;
import com.livingdocs.analysis.impact.ImpactClassifier.BindingGranularity;
import com.livingdocs.analysis.impact.ImpactClassifier.ClaimVerdict;
import com.livingdocs.analysis.impact.ImpactClassifier.DocumentLookupKey;
import com.livingdocs.analysis.impact.ImpactClassifier.LookupCompleteness;
import com.livingdocs.analysis.impact.ImpactClassifier.LookupGranularity;
import com.livingdocs.analysis.impact.ImpactClassifier.ScopeCompleteness;
import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import com.livingdocs.analysis.mapper.C2RequestMapper;
import com.livingdocs.analysis.port.DocumentMappingPort.MappingLookupRequest;
import com.livingdocs.analysis.port.DocumentMappingPort.MappingLookupResult;
import com.livingdocs.analysis.port.DocumentMappingPort.MappingLookupStatus;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class C2DocumentMappingAdapterIntegrationTest {

	private static final String SHA_TARGET = "a".repeat(40);
	private static final String SHA_BOUND = "b".repeat(40);
	private static final String FP_1 = "1".repeat(64);
	private static final String FP_2 = "2".repeat(64);

	private final UUID tenantId = UUID.randomUUID();
	private final UUID workspaceId = UUID.randomUUID();
	private final UUID repoId = UUID.randomUUID();
	private final UUID docId = UUID.randomUUID();
	private final UUID docVersionId = UUID.randomUUID();
	private final UUID linkFileId = UUID.randomUUID();
	private final UUID linkSymbolId = UUID.randomUUID();
	private final JsonMapper json = new JsonMapper();
	private final AtomicInteger batchCalls = new AtomicInteger();

	private HttpServer server;
	private Path secretFile;
	private C2DocumentMappingAdapter adapter;
	private String scenario = "matches";

	@BeforeEach
	void setUp() throws Exception {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", this::handle);
		server.start();
		secretFile = Files.createTempFile("liv127-s04-adapter-", ".secret");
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
		adapter = new C2DocumentMappingAdapter(new C2SnapshotClient(props, Mappers.getMapper(C2RequestMapper.class)));
	}

	@AfterEach
	void tearDown() throws Exception {
		server.stop(0);
		Files.deleteIfExists(secretFile);
	}

	@Test
	void mapsFileOnlyAndExactSymbolLinksAcrossPaginatedAndBatchedRequests() {
		scenario = "matches_multi_batch";
		List<DocumentLookupKey> keys = new ArrayList<>();
		SymbolKey sym = new SymbolKey(
				Kind.METHOD, Optional.of("com.example"), List.of("OrderService"), "place",
				List.of(new SyntacticTypeKey(List.of("String"), false)));

		keys.add(new DocumentLookupKey(
				tenantId.toString(), workspaceId.toString(), repoId.toString(),
				TargetKind.PULL_REQUEST, "refs/pull/42/head", SideRole.BEFORE, SHA_BOUND,
				"src/OrderService.java", LookupGranularity.FILE, Optional.empty()));
		keys.add(new DocumentLookupKey(
				tenantId.toString(), workspaceId.toString(), repoId.toString(),
				TargetKind.PULL_REQUEST, "refs/pull/42/head", SideRole.AFTER, SHA_TARGET,
				"src/OrderService.java", LookupGranularity.SYMBOL, Optional.of(sym)));
		for (int i = 0; i < 105; i++) {
			keys.add(new DocumentLookupKey(
					tenantId.toString(), workspaceId.toString(), repoId.toString(),
					TargetKind.PULL_REQUEST, "refs/pull/42/head", SideRole.AFTER, SHA_TARGET,
					"src/Extra" + i + ".java", LookupGranularity.FILE, Optional.empty()));
		}

		MappingLookupResult result = adapter.lookupBySourceKeys(new MappingLookupRequest(context(), keys));
		assertThat(result.status()).isEqualTo(MappingLookupStatus.COMPLETE);
		assertThat(batchCalls.get()).isGreaterThanOrEqualTo(3);

		var fileResp = result.responses().get(0);
		assertThat(fileResp.completeness()).isEqualTo(LookupCompleteness.COMPLETE);
		assertThat(fileResp.bindings()).hasSize(1);
		assertThat(fileResp.bindings().getFirst().granularity()).isEqualTo(BindingGranularity.FILE_ONLY);
		assertThat(fileResp.bindings().getFirst().claims().getFirst().verdict())
				.isEqualTo(ClaimVerdict.REFERENCED_ENTITY_REQUIRED);
		assertThat(fileResp.bindings().getFirst().bindingId()).isEqualTo(linkFileId.toString());
		assertThat(fileResp.bindings().getFirst().claims().getFirst().claimId()).isEqualTo("link:" + linkFileId);

		var symResp = result.responses().get(1);
		assertThat(symResp.completeness()).isEqualTo(LookupCompleteness.COMPLETE);
		assertThat(symResp.bindings()).hasSize(1);
		assertThat(symResp.bindings().getFirst().granularity()).isEqualTo(BindingGranularity.EXACT_SYMBOL);
		assertThat(symResp.bindings().getFirst().claims().getFirst().verdict())
				.isEqualTo(ClaimVerdict.POTENTIAL_MISMATCH_INITIAL_ONLY);
	}

	@Test
	void failsClosedToIncompleteOnFingerprintDriftIncompleteVersionsOrMissingSha() {
		SymbolKey sym = new SymbolKey(
				Kind.METHOD, Optional.of("com.example"), List.of("OrderService"), "place", List.of());
		DocumentLookupKey key = new DocumentLookupKey(
				tenantId.toString(), workspaceId.toString(), repoId.toString(),
				TargetKind.TRACKED_BRANCH, "refs/heads/main", SideRole.AFTER, SHA_TARGET,
				"src/OrderService.java", LookupGranularity.SYMBOL, Optional.of(sym));

		scenario = "fingerprint_drift";
		MappingLookupResult drift = adapter.lookupBySourceKeys(new MappingLookupRequest(contextBranch(), List.of(key)));
		assertThat(drift.status()).isEqualTo(MappingLookupStatus.INCOMPLETE);

		scenario = "incomplete_version_count";
		MappingLookupResult inc = adapter.lookupBySourceKeys(new MappingLookupRequest(contextBranch(), List.of(key)));
		assertThat(inc.status()).isEqualTo(MappingLookupStatus.INCOMPLETE);

		scenario = "missing_source_sha";
		MappingLookupResult missingSha = adapter.lookupBySourceKeys(new MappingLookupRequest(contextBranch(), List.of(key)));
		assertThat(missingSha.status()).isEqualTo(MappingLookupStatus.INCOMPLETE);

		scenario = "denied";
		assertThat(adapter.lookupBySourceKeys(new MappingLookupRequest(contextBranch(), List.of(key))).status())
				.isEqualTo(MappingLookupStatus.DENIED);

		scenario = "unavailable";
		assertThat(adapter.lookupBySourceKeys(new MappingLookupRequest(contextBranch(), List.of(key))).status())
				.isEqualTo(MappingLookupStatus.UNAVAILABLE);
	}

	private AssessmentContext context() {
		return new AssessmentContext(
				tenantId.toString(), workspaceId.toString(), repoId.toString(),
				TargetKind.PULL_REQUEST, "refs/pull/42/head", "job-1", "attempt-1",
				Optional.of("v1:1:1"), SHA_TARGET, Optional.of(SHA_BOUND),
				Intent.REVISION_COMPARISON, ScopeCompleteness.COMPLETE, true, Optional.empty());
	}

	private AssessmentContext contextBranch() {
		return new AssessmentContext(
				tenantId.toString(), workspaceId.toString(), repoId.toString(),
				TargetKind.TRACKED_BRANCH, "refs/heads/main", "job-2", "attempt-1",
				Optional.of("v1:1:1"), SHA_TARGET, Optional.of(SHA_BOUND),
				Intent.REVISION_COMPARISON, ScopeCompleteness.COMPLETE, true, Optional.empty());
	}

	private void handle(HttpExchange exchange) throws IOException {
		JsonNode req = json.readTree(exchange.getRequestBody().readAllBytes());
		String path = exchange.getRequestURI().getPath();
		if (path.equals("/internal/v1/auth/service-tokens")) {
			ok(exchange, "SERVICE_TOKEN_ISSUED", Map.of(
					"accessToken", "svc-token",
					"tokenType", "Bearer",
					"expiresIn", 60));
			return;
		}
		if (path.equals("/internal/v1/documents/source-links/lookup")) {
			batchCalls.incrementAndGet();
			if (scenario.equals("denied")) {
				problem(exchange, 403, "FORBIDDEN");
				return;
			}
			if (scenario.equals("unavailable")) {
				problem(exchange, 503, "UNAVAILABLE");
				return;
			}
			int page = req.path("page").asInt();
			List<String> paths = new ArrayList<>();
			req.path("changedPaths").forEach(n -> paths.add(n.asString()));
			boolean hasOrderService = paths.contains("src/OrderService.java");

			List<Map<String, Object>> matches = new ArrayList<>();
			boolean hasMore = false;
			String fp = FP_1;
			long incompleteCount = 0L;
			String status = "COMPLETE";

			if (scenario.equals("matches_multi_batch") && hasOrderService) {
				if (page == 0) {
					hasMore = true;
					matches.add(match(linkFileId, "src/OrderService.java", "", "doc-sec-1", SHA_BOUND));
				} else if (page == 1) {
					matches.add(match(linkSymbolId, "src/OrderService.java", "OrderService.place(String)", "sec-2", SHA_BOUND));
				}
			} else if (scenario.equals("fingerprint_drift")) {
				if (page == 0) {
					hasMore = true;
				} else {
					fp = FP_2;
				}
			} else if (scenario.equals("incomplete_version_count")) {
				incompleteCount = 1L;
				status = "INCOMPLETE";
			} else if (scenario.equals("missing_source_sha") && hasOrderService) {
				matches.add(match(linkFileId, "src/OrderService.java", "", "sec-1", ""));
			}

			Map<String, Object> data = new LinkedHashMap<>();
			data.put("status", status);
			data.put("repositoryConnectionId", repoId.toString());
			data.put("page", page);
			data.put("size", 100);
			data.put("hasMore", hasMore);
			data.put("evaluatedVersionCount", 2L);
			data.put("incompleteVersionCount", incompleteCount);
			data.put("mappingFingerprint", fp);
			data.put("matches", matches);
			ok(exchange, "DOCUMENT_SOURCE_LINKS_MATCHED", data);
			return;
		}
		problem(exchange, 404, "NOT_FOUND");
	}

	private Map<String, Object> match(UUID linkId, String sourcePath, String symbol, String sectionRef, String sourceSha) {
		Map<String, Object> m = new LinkedHashMap<>();
		m.put("sourceLinkId", linkId.toString());
		m.put("documentId", docId.toString());
		m.put("documentVersionId", docVersionId.toString());
		m.put("sourcePath", sourcePath);
		m.put("symbol", symbol);
		m.put("sectionRef", sectionRef);
		m.put("sourceSha", sourceSha);
		m.put("versionState", "PUBLISHED");
		m.put("documentStatus", "ACTIVE");
		return m;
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
