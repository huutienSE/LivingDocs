package com.livingdocs.analysis.adapter;

import static org.assertj.core.api.Assertions.assertThat;

import com.livingdocs.analysis.client.C2SnapshotClient;
import com.livingdocs.analysis.config.C2Properties;
import com.livingdocs.analysis.diff.StructuralDiff.SidePresence;
import com.livingdocs.analysis.diff.StructuralDiffInput.Absent;
import com.livingdocs.analysis.diff.StructuralDiffInput.Intent;
import com.livingdocs.analysis.diff.StructuralDiffInput.Present;
import com.livingdocs.analysis.diff.StructuralDiffInput.Unavailable;
import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import com.livingdocs.analysis.mapper.C2RequestMapper;
import com.livingdocs.analysis.port.SourceAuthorityPort.CurrentnessCheckRequest;
import com.livingdocs.analysis.port.SourceAuthorityPort.CurrentnessCheckResult;
import com.livingdocs.analysis.port.SourceAuthorityPort.CurrentnessVerdict;
import com.livingdocs.analysis.port.SourceAuthorityPort.ResolutionStatus;
import com.livingdocs.analysis.port.SourceAuthorityPort.ResolvedSnapshotsResult;
import com.livingdocs.analysis.port.SourceAuthorityPort.SnapshotResolutionRequest;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class C2SourceAuthorityAdapterIntegrationTest {

	private static final String SHA_AFTER = "a".repeat(40);
	private static final String SHA_BEFORE = "b".repeat(40);
	private static final String FINGERPRINT = "f".repeat(64);
	private static final String BLOB_1 = "1".repeat(40);
	private static final String BLOB_2 = "2".repeat(40);
	private static final String BLOB_3 = "3".repeat(40);
	private static final Instant FIXED_NOW = Instant.parse("2026-12-11T12:00:00Z");

	private final UUID tenantId = UUID.randomUUID();
	private final UUID workspaceId = UUID.randomUUID();
	private final UUID repoId = UUID.randomUUID();
	private final JsonMapper json = new JsonMapper();
	private final List<JsonNode> resolveRequests = new CopyOnWriteArrayList<>();
	private final List<JsonNode> validateRequests = new CopyOnWriteArrayList<>();

	private HttpServer server;
	private Path secretFile;
	private C2SourceAuthorityAdapter adapter;
	private String scenario = "ok_pr_revision";

	@BeforeEach
	void setUp() throws Exception {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", this::handle);
		server.start();
		secretFile = Files.createTempFile("liv127-s02-adapter-", ".secret");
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
		adapter = new C2SourceAuthorityAdapter(client, Clock.fixed(FIXED_NOW, ZoneOffset.UTC));
	}

	@AfterEach
	void tearDown() throws Exception {
		server.stop(0);
		Files.deleteIfExists(secretFile);
	}

	@Test
	void validatesCurrentnessWithPullRequestWireTranslationAndFailureMapping() {
		scenario = "validate_pr_current";
		CurrentnessCheckResult current = adapter.validateCurrentness(new CurrentnessCheckRequest(
				tenantId, workspaceId, repoId, TargetKind.PULL_REQUEST, "refs/pull/42/head", SHA_AFTER, "v1:1:1"));
		assertThat(current.verdict()).isEqualTo(CurrentnessVerdict.CURRENT);
		assertThat(current.receipt()).isPresent();
		assertThat(current.receipt().get().targetKind()).isEqualTo(TargetKind.PULL_REQUEST);
		assertThat(current.receipt().get().targetRef()).isEqualTo("refs/pull/42/head");
		assertThat(current.receipt().get().sourceRevision()).isEqualTo(42L);
		assertThat(validateRequests.getLast().path("targetKind").asString()).isEqualTo("PR");
		assertThat(validateRequests.getLast().path("targetRef").asString()).isEqualTo("42");

		scenario = "validate_stale";
		CurrentnessCheckResult stale = adapter.validateCurrentness(new CurrentnessCheckRequest(
				tenantId, workspaceId, repoId, TargetKind.TRACKED_BRANCH, "refs/heads/main", SHA_AFTER, "v1:1:1"));
		assertThat(stale.verdict()).isEqualTo(CurrentnessVerdict.STALE);
		assertThat(stale.reasonCode()).contains("STALE_SHA");

        scenario = "validate_race";
        CurrentnessCheckResult competingObservation = adapter.validateCurrentness(new CurrentnessCheckRequest(
				tenantId, workspaceId, repoId, TargetKind.TRACKED_BRANCH, "refs/heads/main", SHA_AFTER, "v1:1:1"));
        assertThat(competingObservation.verdict()).isEqualTo(CurrentnessVerdict.UNKNOWN);
        assertThat(competingObservation.reasonCode()).contains("SOURCE_OBSERVATION_CONFLICT");

		scenario = "validate_expired";
		CurrentnessCheckResult expired = adapter.validateCurrentness(new CurrentnessCheckRequest(
				tenantId, workspaceId, repoId, TargetKind.PULL_REQUEST, "refs/pull/42/head", SHA_AFTER, "v1:1:1"));
		assertThat(expired.verdict()).isEqualTo(CurrentnessVerdict.UNKNOWN);

		scenario = "denied";
		CurrentnessCheckResult denied = adapter.validateCurrentness(new CurrentnessCheckRequest(
				tenantId, workspaceId, repoId, TargetKind.TRACKED_BRANCH, "refs/heads/main", SHA_AFTER, "v1:1:1"));
		assertThat(denied.verdict()).isEqualTo(CurrentnessVerdict.DENIED);

		scenario = "unavailable";
		CurrentnessCheckResult unavailable = adapter.validateCurrentness(new CurrentnessCheckRequest(
				tenantId, workspaceId, repoId, TargetKind.TRACKED_BRANCH, "refs/heads/main", SHA_AFTER, "v1:1:1"));
		assertThat(unavailable.verdict()).isEqualTo(CurrentnessVerdict.UNKNOWN);
	}

	@Test
	void resolvesPullRequestRevisionComparisonIncludingAddedRenamedAndRemovedFiles() {
		scenario = "ok_pr_revision";
		ResolvedSnapshotsResult resolved = adapter.resolveSnapshots(new SnapshotResolutionRequest(
				tenantId, workspaceId, repoId, TargetKind.PULL_REQUEST, "refs/pull/42/head",
				Intent.REVISION_COMPARISON, Optional.of(SHA_BEFORE), SHA_AFTER, "v1:1:1"));

		assertThat(resolved.status()).isEqualTo(ResolutionStatus.RESOLVED);
		assertThat(resolved.scopeManifest()).isPresent();
		assertThat(resolved.scopeManifest().get().targetKind()).isEqualTo(TargetKind.PULL_REQUEST);
		assertThat(resolved.scopeManifest().get().targetRef()).isEqualTo("refs/pull/42/head");
		assertThat(resolved.scopeManifest().get().eligibleFileCount()).isEqualTo(3);
		assertThat(resolved.snapshotPairs()).hasSize(3);

		var addedPair = resolved.snapshotPairs().get(0);
		assertThat(addedPair.beforeSide()).containsInstanceOf(Absent.class);
		assertThat(addedPair.afterOrTargetSide()).isInstanceOf(Present.class);

		var renamedPair = resolved.snapshotPairs().get(1);
		assertThat(renamedPair.beforeSide()).containsInstanceOf(Present.class);
		assertThat(renamedPair.afterOrTargetSide()).isInstanceOf(Present.class);
		assertThat(renamedPair.explicitAssociation()).isPresent();
		assertThat(renamedPair.explicitAssociation().get().beforePath()).isEqualTo("src/OldName.java");
		assertThat(renamedPair.explicitAssociation().get().afterPath()).isEqualTo("src/NewName.java");

		var removedPair = resolved.snapshotPairs().get(2);
		assertThat(removedPair.beforeSide()).containsInstanceOf(Present.class);
		assertThat(removedPair.afterOrTargetSide()).isInstanceOf(Absent.class);

		assertThat(resolveRequests.getFirst().path("targetKind").asString()).isEqualTo("PR");
		assertThat(resolveRequests.getFirst().path("targetRef").asString()).isEqualTo("42");
	}

	@Test
	void resolvesInitialAssessmentWithoutBeforeSides() {
		scenario = "ok_initial";
		ResolvedSnapshotsResult resolved = adapter.resolveSnapshots(new SnapshotResolutionRequest(
				tenantId, workspaceId, repoId, TargetKind.TRACKED_BRANCH, "refs/heads/main",
				Intent.INITIAL_ASSESSMENT, Optional.empty(), SHA_AFTER, "v1:1:1"));

		assertThat(resolved.status()).isEqualTo(ResolutionStatus.RESOLVED);
		assertThat(resolved.snapshotPairs()).hasSize(1);
		var pair = resolved.snapshotPairs().getFirst();
		assertThat(pair.beforeSide()).isEmpty();
		assertThat(pair.explicitAssociation()).isEmpty();
		assertThat(pair.afterOrTargetSide()).isInstanceOf(Present.class);
		assertThat(resolved.snapshotProofs()).hasSize(1);
	}

	@Test
	void marksPartialOrMismatchedBlobsFailClosedNeverComplete() {
		scenario = "partial_blob_mismatch";
		ResolvedSnapshotsResult resolved = adapter.resolveSnapshots(new SnapshotResolutionRequest(
				tenantId, workspaceId, repoId, TargetKind.TRACKED_BRANCH, "refs/heads/main",
				Intent.REVISION_COMPARISON, Optional.of(SHA_BEFORE), SHA_AFTER, "v1:1:1"));

		assertThat(resolved.status()).isEqualTo(ResolutionStatus.RESOLVED);
		assertThat(resolved.scopeManifest()).isPresent();
		assertThat(resolved.scopeManifest().get().eligibleFileCount()).isGreaterThan(resolved.snapshotPairs().size());
		assertThat(resolved.snapshotPairs().getFirst().afterOrTargetSide()).isInstanceOf(Unavailable.class);
		assertThat(resolved.snapshotProofs())
				.anyMatch(p -> p.provenance().presence() == SidePresence.UNAVAILABLE);
	}

	@Test
	void mapsDeniedAndUnavailableErrorsDuringResolution() {
		scenario = "denied";
		ResolvedSnapshotsResult denied = adapter.resolveSnapshots(new SnapshotResolutionRequest(
				tenantId, workspaceId, repoId, TargetKind.TRACKED_BRANCH, "refs/heads/main",
				Intent.INITIAL_ASSESSMENT, Optional.empty(), SHA_AFTER, "v1:1:1"));
		assertThat(denied.status()).isEqualTo(ResolutionStatus.DENIED);

		scenario = "unavailable";
		ResolvedSnapshotsResult unavailable = adapter.resolveSnapshots(new SnapshotResolutionRequest(
				tenantId, workspaceId, repoId, TargetKind.TRACKED_BRANCH, "refs/heads/main",
				Intent.INITIAL_ASSESSMENT, Optional.empty(), SHA_AFTER, "v1:1:1"));
		assertThat(unavailable.status()).isEqualTo(ResolutionStatus.UNAVAILABLE);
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
		if (path.equals("/internal/v1/source/validate")) {
			validateRequests.add(req);
			if (scenario.equals("denied")) {
				problem(exchange, 403, "FORBIDDEN_SCOPE");
				return;
			}
			if (scenario.equals("unavailable")) {
				problem(exchange, 503, "SOURCE_UNAVAILABLE");
				return;
			}
			if (scenario.equals("validate_stale")) {
				problem(exchange, 409, "STALE_SHA");
				return;
			}
            if (scenario.equals("validate_race")) {
                problem(exchange, 409, "SOURCE_OBSERVATION_CONFLICT");
                return;
            }

			Instant expiresAt = scenario.equals("validate_expired")
					? FIXED_NOW.minusSeconds(10)
					: FIXED_NOW.plusSeconds(30);
			ok(exchange, "SOURCE_VALIDATED", Map.ofEntries(
					Map.entry("validationStatus", "PASS"),
					Map.entry("reason", "CURRENT"),
					Map.entry("validationId", UUID.randomUUID().toString()),
					Map.entry("tenantId", tenantId.toString()),
					Map.entry("workspaceId", workspaceId.toString()),
					Map.entry("repositoryConnectionId", repoId.toString()),
					Map.entry("targetKind", req.path("targetKind").asString()),
					Map.entry("targetRef", req.path("targetRef").asString()),
					Map.entry("validatedHeadSha", SHA_AFTER),
					Map.entry("configRevision", "v1:1:1"),
					Map.entry("sourceRevision", "42"),
					Map.entry("checkedAt", FIXED_NOW.toString()),
					Map.entry("expiresAt", expiresAt.toString())));
			return;
		}
		if (path.equals("/internal/v1/source/resolve")) {
			resolveRequests.add(req);
			if (scenario.equals("denied")) {
				problem(exchange, 403, "FORBIDDEN_SCOPE");
				return;
			}
			if (scenario.equals("unavailable")) {
				problem(exchange, 503, "SOURCE_UNAVAILABLE");
				return;
			}
			Map<String, Object> body = new LinkedHashMap<>();
			body.put("tenantId", tenantId.toString());
			body.put("workspaceId", workspaceId.toString());
			body.put("repositoryConnectionId", repoId.toString());
			body.put("targetKind", req.path("targetKind").asString());
			body.put("targetRef", req.path("targetRef").asString());
			body.put("targetState", "PRESENT");
			body.put("resolvedSha", SHA_AFTER);
			body.put("configRevision", "v1:1:1");
			body.put("sourceRevision", "12");
			body.put("targetGeneration", 1L);
			body.put("baseSha", SHA_BEFORE);
			body.put("mergeBaseSha", SHA_BEFORE);
			body.put("snapshotFingerprint", FINGERPRINT);
			ok(exchange, "SOURCE_RESOLVED", body);
			return;
		}
		if (path.equals("/internal/v1/source/content")) {
			String mode = req.path("mode").asString();
			String kind = req.path("targetKind").asString();
			String wireKind = "TRACKED_BRANCH".equals(kind) ? "BRANCH" : kind;
			String wireRef = req.path("targetRef").asString();
			if ("MANIFEST".equals(mode)) {
				List<Map<String, Object>> files;
				if (scenario.equals("ok_pr_revision")) {
					files = List.of(
							manifestFile("src/Added.java", null, "added", null, blobMeta(BLOB_1, 18)),
							manifestFile("src/NewName.java", "src/OldName.java", "renamed", blobMeta(BLOB_2, 19), blobMeta(BLOB_3, 19)),
							manifestFile("src/Removed.java", null, "removed", blobMeta(BLOB_2, 19), null));
				} else {
					files = List.of(manifestFile("src/Main.java", null, "modified", blobMeta(BLOB_1, 18), blobMeta(BLOB_2, 18)));
				}
				ok(exchange, "SOURCE_CONTENT_READ", Map.ofEntries(
						Map.entry("repositoryConnectionId", repoId.toString()),
						Map.entry("targetKind", wireKind),
						Map.entry("targetRef", wireRef),
						Map.entry("headSha", SHA_AFTER),
						Map.entry("baseSha", SHA_BEFORE),
						Map.entry("mergeBaseSha", SHA_BEFORE),
						Map.entry("configRevision", "v1:1:1"),
						Map.entry("targetGeneration", 1L),
						Map.entry("snapshotFingerprint", FINGERPRINT),
						Map.entry("completeness", scenario.equals("partial_blob_mismatch") ? "PARTIAL" : "COMPLETE"),
						Map.entry("page", 0),
						Map.entry("size", 100),
						Map.entry("totalFiles", files.size()),
						Map.entry("hasMore", false),
						Map.entry("files", files)));
				return;
			}
			// mode == FILE
			String beforePath = req.path("beforePath").isString() ? req.path("beforePath").asString() : null;
			String afterPath = req.path("afterPath").isString() ? req.path("afterPath").asString() : null;
			Map<String, Object> contentData = new LinkedHashMap<>();
			contentData.put("repositoryConnectionId", repoId.toString());
			contentData.put("targetKind", wireKind);
			contentData.put("targetRef", wireRef);
			contentData.put("headSha", SHA_AFTER);
			contentData.put("snapshotFingerprint", FINGERPRINT);
			contentData.put("completeness", "COMPLETE");
			contentData.put("page", 0);
			contentData.put("size", 100);
			contentData.put("totalFiles", 1);
			contentData.put("hasMore", false);
			if (beforePath != null) {
				contentData.put("before", Map.of(
						"path", beforePath,
						"blobSha", req.path("beforeBlobSha").asString(),
						"byteSize", beforePath.endsWith("Main.java") ? 18 : 19,
						"availability", "AVAILABLE",
						"content", beforePath.endsWith("Main.java") ? "class Main { }\n   " : "class OldCode { }\n "));
			}
			if (afterPath != null) {
				String sha = scenario.equals("partial_blob_mismatch") ? "e".repeat(40) : req.path("afterBlobSha").asString();
				String body = afterPath.endsWith("Added.java") ? "class Added { }\n  "
						: afterPath.endsWith("Main.java") ? "class Main2 { }\n  " : "class NewCode { }\n ";
				contentData.put("after", Map.of(
						"path", afterPath,
						"blobSha", sha,
						"byteSize", body.getBytes(StandardCharsets.UTF_8).length,
						"availability", "AVAILABLE",
						"content", body));
			}
			ok(exchange, "SOURCE_CONTENT_READ", contentData);
			return;
		}
		problem(exchange, 404, "NOT_FOUND");
	}

	private static Map<String, Object> blobMeta(String sha, long size) {
		return Map.of("blobSha", sha, "byteSize", size, "availability", "AVAILABLE");
	}

	private static Map<String, Object> manifestFile(
			String path, String previousPath, String status,
			Map<String, Object> baseBlob, Map<String, Object> headBlob) {
		Map<String, Object> file = new LinkedHashMap<>();
		file.put("path", path);
		file.put("status", status);
		if (previousPath != null) {
			file.put("previousPath", previousPath);
		}
		if (baseBlob != null) {
			file.put("baseBlob", baseBlob);
		}
		if (headBlob != null) {
			file.put("headBlob", headBlob);
		}
		return file;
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
