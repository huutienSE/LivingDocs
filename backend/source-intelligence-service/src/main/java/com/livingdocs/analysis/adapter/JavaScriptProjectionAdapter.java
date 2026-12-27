package com.livingdocs.analysis.adapter;

import com.livingdocs.analysis.ast.BehavioralChangeFacts;
import com.livingdocs.analysis.ast.BehavioralChangeFacts.Change;
import com.livingdocs.analysis.ast.BehavioralChangeFacts.Entry;
import com.livingdocs.analysis.ast.BehavioralChangeFacts.Invocation;
import com.livingdocs.analysis.diff.StructuralDiff.SidePresence;
import com.livingdocs.analysis.diff.StructuralDiff.SideRole;
import com.livingdocs.analysis.diff.StructuralDiffInput.Absent;
import com.livingdocs.analysis.diff.StructuralDiffInput.Present;
import com.livingdocs.analysis.diff.StructuralDiffInput.Side;
import com.livingdocs.analysis.evidence.SourceEvidenceMapper.SnapshotProof;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.JavaScriptChangeLocator;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.JavaScriptFactLocator;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.JavaScriptFileDiagnostic;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.JavaScriptProjectionDiagnostic;
import com.livingdocs.analysis.port.SourceAuthorityPort.ResolvedSnapshotsResult;
import com.livingdocs.analysis.port.SourceAuthorityPort.SnapshotPair;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class JavaScriptProjectionAdapter {

	private static final int MAX_FILES = 64;
	private static final int MAX_FILE_BYTES = 128 * 1024;
	private static final int MAX_SOURCE_BYTES = 2 * 1024 * 1024;
	private static final int MAX_WIRE_BYTES = 4 * 1024 * 1024;
	private static final int MAX_FACTS = 2_000;
	private static final int MAX_SAMPLE_CHANGES = 12;
	private static final int TIMEOUT_SECONDS = 10;
	private static final Pattern UNSAFE_PATH_CHAR = Pattern.compile("[\\p{Cc}\\p{Cf}\\\\]");
	private static final Pattern TEST_PATH = Pattern.compile(
			"(^|/)(tests?|__tests__|specs?|__specs__)/|\\.(test|spec)\\.jsx?$", Pattern.CASE_INSENSITIVE);
	private static final Pattern SYMBOL = Pattern.compile("[A-Za-z0-9_$./@<>#-]{1,128}");
	private static final Pattern FINGERPRINT = Pattern.compile("[0-9a-f]{64}");
	private static final Set<String> FACT_KINDS = Set.of(
			"FUNCTION", "COMPONENT", "IMPORT", "RE_EXPORT", "CALL", "CONTROL_FLOW", "JSX_EVENT");
	private static final Set<String> CHANGE_KINDS = Set.of("ADDED", "REMOVED", "MODIFIED");
	private static final Set<String> PARSER_REASONS = Set.of(
			"PARSE_ERROR", "DYNAMIC_LEXICAL_SCOPE", "AST_BUDGET_EXCEEDED", "FACT_BUDGET_EXCEEDED",
			"SNAPSHOT_FILE_MISSING", "NO_PRESENT_SIDE", "AMBIGUOUS_FACT_MATCH", "TIME_BUDGET_EXCEEDED",
			"PARSER_WORKER_FAILED", "PARSER_WORKER_STOPPED", "PARSER_WORKER_UNAVAILABLE",
			"SOURCE_BUDGET_EXCEEDED", "INPUT_BUDGET_EXCEEDED");
	private final JsonMapper jsonMapper;
	private final Path node;
	private final Path script;
	private final Semaphore processSlots = new Semaphore(2);

	@Autowired
	public JavaScriptProjectionAdapter(JsonMapper jsonMapper) {
		this(jsonMapper, Path.of("/opt/livingdocs/bin/node"), Path.of("/opt/livingdocs/s03-js/project-source.mjs"));
	}

	JavaScriptProjectionAdapter(JsonMapper jsonMapper, Path node, Path script) {
		this.jsonMapper = jsonMapper;
		this.node = node;
		this.script = script;
	}

	public JavaScriptProjectionDiagnostic project(String baseSha, String headSha, ResolvedSnapshotsResult resolved) {
		return projectBehavior(baseSha, headSha, resolved, null).diagnostic();
	}

	@FunctionalInterface
	public interface DependencyReader {
		List<SnapshotProof> read(String anchor, List<String> paths);
	}

	public record Projection(JavaScriptProjectionDiagnostic diagnostic, List<Change> changes) {}

	public Projection projectBehavior(String baseSha, String headSha, ResolvedSnapshotsResult resolved,
			DependencyReader dependencyReader) {
		var pairs = new LinkedHashMap<String, SnapshotPair>();
		var duplicates = new HashSet<String>();
		for (SnapshotPair pair : resolved.snapshotPairs()) {
			var changedPaths = Stream.concat(pair.beforeSide().stream(), Stream.of(pair.afterOrTargetSide()))
					.map(Side::path).filter(JavaScriptProjectionAdapter::isJavaScript).distinct().toList();
			for (String path : changedPaths) {
				if (pairs.putIfAbsent(path, pair) != null) {
					duplicates.add(path);
				}
			}
		}
		if (pairs.isEmpty()) {
			return new Projection(null, List.of());
		}
		if (pairs.size() > MAX_FILES) {
			return new Projection(summary(baseSha, headSha, pairs.size(), "FILE_BUDGET_EXCEEDED", List.of()), List.of());
		}

		var proofs = new HashMap<ProofKey, SnapshotProof>();
		var duplicateProofs = new HashSet<ProofKey>();
		for (SnapshotProof proof : resolved.snapshotProofs()) {
			var key = new ProofKey(proof.sideRole(), proof.provenance().path());
			if (proofs.putIfAbsent(key, proof) != null) {
				duplicateProofs.add(key);
			}
		}
		duplicateProofs.forEach(proofs::remove);

		var diagnostics = new LinkedHashMap<String, JavaScriptFileDiagnostic>();
		var beforeFiles = new LinkedHashMap<String, String>();
		var afterFiles = new LinkedHashMap<String, String>();
		int sourceBytes = 0;
		for (var entry : pairs.entrySet()) {
			String path = entry.getKey();
			SnapshotPair pair = entry.getValue();
			Side before = pair.beforeSide().orElse(null);
			Side after = pair.afterOrTargetSide();
			if (!safePath(path) || duplicates.contains(path) || before == null || !path.equals(before.path())
					|| !path.equals(after.path()) || pair.explicitAssociation().isPresent()
					|| !hasProof(before, SideRole.BEFORE, baseSha, proofs)
					|| !hasProof(after, SideRole.AFTER, headSha, proofs)) {
				diagnostics.put(path, incomplete(path, "UNSUPPORTED_OR_UNVERIFIED_SNAPSHOT"));
				continue;
			}

			String beforeSource = source(before);
			String afterSource = source(after);
			int beforeBytes = byteCount(beforeSource);
			int afterBytes = byteCount(afterSource);
			if (beforeBytes > MAX_FILE_BYTES || afterBytes > MAX_FILE_BYTES
					|| sourceBytes + beforeBytes + afterBytes > MAX_SOURCE_BYTES) {
				diagnostics.put(path, incomplete(path, "SOURCE_BUDGET_EXCEEDED"));
				continue;
			}
			sourceBytes += beforeBytes + afterBytes;
			beforeFiles.put(path, beforeSource);
			afterFiles.put(path, afterSource);
		}

		List<Change> behavior = new ArrayList<>();
		if (!beforeFiles.isEmpty()) {
			try {
				var changed = new LinkedHashMap<>(beforeFiles);
				Map<String, JsonNode> results = readProjection(baseSha, headSha, beforeFiles, afterFiles, changed.keySet());
				boolean dependenciesVerified = dependencyReader != null && supplementDependencies(results, proofs, dependencyReader,
						baseSha, headSha, beforeFiles, afterFiles);
				if (dependenciesVerified) {
					results = readProjection(baseSha, headSha, beforeFiles, afterFiles, changed.keySet());
				}
				if (dependenciesVerified) {
					var linked = results.values().stream().map(row -> row.path("flow").path("links"))
							.filter(JsonNode::isArray).toList();
					if (linked.size() == 1 && linked.getFirst().size() <= 2) {
						for (var link : linked.getFirst()) {
							String anchor = link.path("anchor").asString("");
							String path = link.path("path").asString("");
							if (!changed.containsKey(anchor) || !safePath(path) || !isJavaScript(path)
									|| !"PRODUCTION".equals(classification(anchor)) || !"PRODUCTION".equals(classification(path))
									|| beforeFiles.containsKey(path) || !addDependencies(proofs, dependencyReader, baseSha,
									headSha, beforeFiles, afterFiles, anchor, List.of(path))) {
								dependenciesVerified = false;
								break;
							}
						}
						if (dependenciesVerified) results = readProjection(baseSha, headSha, beforeFiles, afterFiles, changed.keySet());
					}
				}
				for (String path : changed.keySet()) {
					var row = results.get(path);
					var diagnostic = verifyFile(path, row, baseSha, headSha,
							beforeFiles.get(path), afterFiles.get(path));
					diagnostics.put(path, diagnostic);
					if (dependenciesVerified && diagnostic.verifiedStructural() && "PRODUCTION".equals(diagnostic.classification())) {
						behavior.addAll(BehavioralChangeFacts.compare(
								behaviorSnapshot(row.path("before"), baseSha, path, beforeFiles),
								behaviorSnapshot(row.path("after"), headSha, path, afterFiles)));
					}
				}
				if (behavior.size() == 1 && dependenciesVerified) {
					var verified = new HashSet<String>();
					afterFiles.forEach((path, source) -> {
						if ("PRODUCTION".equals(classification(path)) && (!changed.containsKey(path)
								|| diagnostics.get(path).verifiedStructural())) verified.add(path);
					});
					var javaSources = resolved.snapshotPairs().stream().map(SnapshotPair::afterOrTargetSide)
							.filter(Present.class::isInstance).map(Present.class::cast)
							.filter(side -> side.path().endsWith(".java") && !TEST_PATH.matcher(side.path()).find()
									&& !side.path().endsWith("Test.java") && !side.path().endsWith("Tests.java")
									&& hasProof(side, SideRole.AFTER, headSha, proofs)).toList();
					var trigger = behavior.getFirst();
					var flow = results.get(trigger.path()).path("flow");
					if (flow.isObject()) {
						behavior.clear();
						com.livingdocs.analysis.ast.BehavioralEvidenceGraph.link(trigger, flow, afterFiles, javaSources, verified)
								.ifPresent(behavior::add);
					}
				}
			} catch (ProjectionFailure failure) {
				behavior.clear();
				beforeFiles.keySet().forEach(path -> diagnostics.put(path, incomplete(path, failure.reason)));
			} catch (JacksonException failure) {
				behavior.clear();
				beforeFiles.keySet().forEach(path -> diagnostics.put(path, incomplete(path, "INVALID_PROJECTION_JSON")));
			}
		}

		return new Projection(summary(baseSha, headSha, pairs.size(), null, List.copyOf(diagnostics.values())),
				List.copyOf(behavior));
	}

	private Map<String, JsonNode> readProjection(String base, String head, Map<String, String> before,
			Map<String, String> after, Set<String> paths) throws ProjectionFailure {
		byte[] input = jsonMapper.writeValueAsBytes(Map.of("base", Map.of("sha", base, "files", before),
				"head", Map.of("sha", head, "files", after), "paths", paths));
		return bindFiles(jsonMapper.readTree(invoke(input)), base, head, paths);
	}

	private static boolean supplementDependencies(Map<String, JsonNode> results, Map<ProofKey, SnapshotProof> originals,
			DependencyReader reader, String base, String head, Map<String, String> before, Map<String, String> after) {
		for (String anchor : results.keySet().stream().sorted().toList()) {
			if (!"PRODUCTION".equals(classification(anchor))) continue;
			JsonNode row = results.get(anchor);
			Set<String> beforeEffect = reachableCalls(row.path("before"), anchor, true);
			Set<String> afterEffect = reachableCalls(row.path("after"), anchor, true);
			Set<String> afterEvent = reachableCalls(row.path("after"), anchor, false);
			for (JsonNode old : row.path("before").path("facts")) {
				if (!"CALL".equals(old.path("kind").asString())) continue;
				JsonNode paths = old.path("details").path("reference").path("dependencyPaths");
				if (!paths.isArray() || paths.isEmpty() || paths.size() > 4) continue;
				String target = old.path("details").path("target").asString();
				if (!beforeEffect.contains(target) || afterEffect.contains(target) || !afterEvent.contains(target)) continue;
				var requested = StreamSupport.stream(paths.spliterator(), false).map(JsonNode::asString)
						.filter(path -> safePath(path) && isJavaScript(path))
						.filter(path -> !before.containsKey(path) && !after.containsKey(path)).toList();
				if (requested.size() != paths.size()) continue;
				return addDependencies(originals, reader, base, head, before, after, anchor, requested);
			}
		}
		return true;
	}

	private static boolean addDependencies(Map<ProofKey, SnapshotProof> originals, DependencyReader reader,
			String base, String head, Map<String, String> before, Map<String, String> after, String anchor, List<String> requested) {
		var anchorProof = originals.get(new ProofKey(SideRole.AFTER, anchor));
		if (anchorProof == null) return false;
		var newBefore = new LinkedHashMap<String, String>();
		var newAfter = new LinkedHashMap<String, String>();
		for (var proof : reader.read(anchor, requested)) {
			var p = proof.provenance();
			if (!requested.contains(p.path()) || !anchorProof.provenance().snapshot().repository()
					.equals(p.snapshot().repository())) return false;
			var side = proof.sideRole();
			var files = side == SideRole.BEFORE && base.equals(p.snapshot().sha()) ? newBefore
					: side == SideRole.AFTER && head.equals(p.snapshot().sha()) ? newAfter : null;
			if (files == null || files.containsKey(p.path())) return false;
			if (p.presence() == SidePresence.PRESENT && proof.exactDecodedSource().isPresent()) {
				files.put(p.path(), proof.exactDecodedSource().get());
			} else if (p.presence() == SidePresence.ABSENT && proof.exactDecodedSource().isEmpty()) {
				files.put(p.path(), null);
			} else return false;
		}
		if (!newBefore.keySet().containsAll(requested) || !newAfter.keySet().containsAll(requested)) return false;
		before.putAll(newBefore);
		after.putAll(newAfter);
		return true;
	}

	private static Set<String> reachableCalls(JsonNode side, String path, boolean effect) {
		var pending = new ArrayList<String>();
		var visited = new HashSet<String>();
		var calls = new HashSet<String>();
		JsonNode facts = side.path("facts");
		for (JsonNode fact : facts) {
			JsonNode details = fact.path("details");
			if (effect && "FUNCTION".equals(fact.path("kind").asString())
					&& "REACT_EFFECT".equals(details.path("trigger").asString())) {
				pending.add(fact.path("symbol").asString());
			} else if (!effect && "JSX_EVENT".equals(fact.path("kind").asString())) {
				var reference = details.path("reference");
				if ("STATIC_REFERENCE".equals(reference.path("status").asString())
						&& path.equals(reference.path("declaration").path("path").asString())) {
					pending.add(reference.path("declaration").path("symbol").asString());
				}
			}
		}
		for (int index = 0; index < pending.size() && index < 64; index++) {
			String owner = pending.get(index);
			if (!visited.add(owner)) continue;
			for (JsonNode fact : facts) {
				if (!"CALL".equals(fact.path("kind").asString()) || !owner.equals(fact.path("owner").asString())) continue;
				calls.add(fact.path("details").path("target").asString());
				var reference = fact.path("details").path("reference");
				if ("STATIC_REFERENCE".equals(reference.path("status").asString())
						&& path.equals(reference.path("declaration").path("path").asString())) {
					pending.add(reference.path("declaration").path("symbol").asString());
				}
			}
		}
		return calls;
	}

	private static BehavioralChangeFacts.Snapshot behaviorSnapshot(JsonNode side, String sha, String path,
			Map<String, String> files) {
		var entries = new ArrayList<Entry>();
		var invocations = new ArrayList<Invocation>();
		var verified = verifySide(side, sha, path, files.get(path));
		verified.facts().forEach((fact, locator) -> {
			JsonNode details = fact.path("details");
			if ("FUNCTION".equals(locator.kind()) && "REACT_EFFECT".equals(details.path("trigger").asString())) {
				entries.add(new Entry(locator, fact.path("symbol").asString(), true));
			}
			JsonNode reference = details.path("reference");
			if (!"STATIC_REFERENCE".equals(reference.path("status").asString())) return;
			JsonNode declaration = reference.path("declaration");
			String declarationPath = declaration.path("path").asString();
			String declarationSymbol = declaration.path("symbol").asString();
			String source = files.get(declarationPath);
			if (source == null || !sha.equals(declaration.path("sha").asString())
					|| !"PRODUCTION".equals(classification(declarationPath)) || !SYMBOL.matcher(declarationSymbol).matches()) return;
			int first = coordinate(declaration.path("startLine"));
			int last = coordinate(declaration.path("endLine"));
			String[] lines = source.split("\\r\\n|[\\r\\n\\u2028\\u2029]", -1);
			int startColumn = coordinate(declaration.path("startColumn"));
			int endColumn = coordinate(declaration.path("endColumn"));
			if (!inSource(lines, first, startColumn) || !inSource(lines, last, endColumn)
					|| last < first || (last == first && endColumn <= startColumn)) return;
			if ("JSX_EVENT".equals(locator.kind()) && path.equals(declarationPath)) {
				entries.add(new Entry(locator, declarationSymbol, false));
			}
			if ("CALL".equals(locator.kind())) {
				invocations.add(new Invocation(locator, fact.path("owner").asString(), new JavaScriptFactLocator(
						"FUNCTION", sha, declarationPath, declarationSymbol, first, startColumn, last, endColumn)));
			}
		});
		return new BehavioralChangeFacts.Snapshot(entries, invocations);
	}

	private byte[] invoke(byte[] input) throws ProjectionFailure {
		if (input.length > MAX_WIRE_BYTES) {
			throw new ProjectionFailure("INPUT_BUDGET_EXCEEDED");
		}
		if (!processSlots.tryAcquire()) {
			throw new ProjectionFailure("PROJECTION_BUSY");
		}
		Process process = null;
		try {
			var builder = new ProcessBuilder(node.toString(), "--permission", "--allow-worker", "--no-addons",
					"--allow-fs-read=" + script.getParent() + "/*", "--max-old-space-size=128", script.toString());
			builder.environment().clear();
			builder.redirectError(ProcessBuilder.Redirect.DISCARD);
			Process child = builder.start();
			process = child;
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
			FutureTask<byte[]> read = new FutureTask<>(() -> {
				try (var stdout = child.getInputStream()) {
					return stdout.readNBytes(MAX_WIRE_BYTES + 1);
				}
			});
			FutureTask<Void> write = new FutureTask<>(() -> {
				try (var stdin = child.getOutputStream()) {
					stdin.write(input);
				}
				return null;
			});
			Thread.startVirtualThread(read);
			Thread.startVirtualThread(write);
			byte[] output = read.get(remaining(deadline), TimeUnit.NANOSECONDS);
			if (output.length > MAX_WIRE_BYTES) {
				throw new ProjectionFailure("OUTPUT_BUDGET_EXCEEDED");
			}
			write.get(remaining(deadline), TimeUnit.NANOSECONDS);
			if (!child.waitFor(remaining(deadline), TimeUnit.NANOSECONDS)) {
				throw new ProjectionFailure("PROJECTION_TIMEOUT");
			}
			if (child.exitValue() != 0) {
				throw new ProjectionFailure("PROJECTION_PROCESS_FAILED");
			}
			return output;
		} catch (InterruptedException interrupted) {
			Thread.currentThread().interrupt();
			throw new ProjectionFailure("PROJECTION_INTERRUPTED");
		} catch (TimeoutException timeout) {
			throw new ProjectionFailure("PROJECTION_TIMEOUT");
		} catch (IOException | ExecutionException failure) {
			throw new ProjectionFailure("PROJECTION_PROCESS_FAILED");
		} finally {
			if (process != null && process.isAlive()) {
				process.destroyForcibly();
			}
			processSlots.release();
		}
	}

	private static long remaining(long deadline) {
		return Math.max(0L, deadline - System.nanoTime());
	}

	private static Map<String, JsonNode> bindFiles(JsonNode result, String base, String head, Set<String> paths)
			throws ProjectionFailure {
		if (result == null || !base.equals(result.path("baseSha").asString())
				|| !head.equals(result.path("headSha").asString())) {
			String reason = result == null ? "" : result.path("diagnostics").path(0).path("code").asString();
			throw new ProjectionFailure(PARSER_REASONS.contains(reason) ? reason : "INVALID_PROJECTION_BINDING");
		}
		var files = new HashMap<String, JsonNode>();
		JsonNode rows = result.path("files");
		if (!rows.isArray() || rows.size() != paths.size()) {
			throw new ProjectionFailure("INVALID_PROJECTION_BINDING");
		}
		for (JsonNode row : rows) {
			String path = row.path("path").asString();
			if (!paths.contains(path) || files.putIfAbsent(path, row) != null) {
				throw new ProjectionFailure("INVALID_PROJECTION_BINDING");
			}
		}
		return files;
	}

	private static JavaScriptFileDiagnostic verifyFile(String path, JsonNode row, String base, String head,
			String beforeSource, String afterSource) {
		String classification = classification(path);
		if (!classification.equals(row.path("classification").asString())) {
			return incomplete(path, "INVALID_PROJECTION_CLASSIFICATION");
		}
		var before = verifySide(row.path("before"), base, path, beforeSource);
		var after = verifySide(row.path("after"), head, path, afterSource);
		boolean parsed = before.parsed() && after.parsed() && (beforeSource != null || afterSource != null);
		JsonNode changes = row.path("changes");
		boolean valid = parsed && before.valid() && after.valid() && changes.isArray()
				&& changes.size() <= 2 * MAX_FACTS && "COMPLETE".equals(row.path("structuralStatus").asString());
		var sample = new ArrayList<JavaScriptChangeLocator>();
		var sampleKinds = new HashSet<String>();
		if (valid) {
			for (JsonNode change : changes) {
				String kind = change.path("change").asString();
				var left = before.facts().get(change.path("before"));
				var right = after.facts().get(change.path("after"));
				boolean removed = "REMOVED".equals(kind);
				boolean added = "ADDED".equals(kind);
				if (!CHANGE_KINDS.contains(kind)
						|| (added ? !change.path("before").isNull() : left == null)
						|| (removed ? !change.path("after").isNull() : right == null)
						|| (left != null && right != null && !left.kind().equals(right.kind()))) {
					valid = false;
					break;
				}
				var locator = right == null ? left : right;
				if (sample.size() < MAX_SAMPLE_CHANGES && sampleKinds.add(kind + ":" + locator.kind())) {
					sample.add(new JavaScriptChangeLocator(kind, left, right));
				}
			}
		}
		String reference = valid && "COMPLETE".equals(row.path("referenceStatus").asString())
				? "COMPLETE" : "INCOMPLETE";
		String reason = valid ? null : failureReason(row);
		return new JavaScriptFileDiagnostic(path, classification, parsed, valid, reference, reason,
				valid ? changes.size() : 0, valid ? List.copyOf(sample) : List.of());
	}

	private static VerifiedSide verifySide(JsonNode side, String sha, String path, String source) {
		if (!sha.equals(side.path("sha").asString())) {
			return new VerifiedSide(false, false, Map.of());
		}
		JsonNode facts = side.path("facts");
		String state = side.path("state").asString();
		if (source == null) {
			boolean absent = "ABSENT".equals(state) && facts.isArray() && facts.isEmpty();
			return new VerifiedSide(absent, absent, Map.of());
		}
		boolean parsed = "PRESENT".equals(state) && fingerprint(source).equals(side.path("contentSha256").asString());
		if (!parsed || !facts.isArray() || facts.size() > MAX_FACTS) {
			return new VerifiedSide(parsed, false, Map.of());
		}
		String[] lines = source.split("\\r\\n|[\\r\\n\\u2028\\u2029]", -1);
		var verified = new HashMap<JsonNode, JavaScriptFactLocator>();
		for (JsonNode fact : facts) {
			JsonNode evidence = fact.path("evidence");
			String kind = fact.path("kind").asString();
			String symbol = fact.path("symbol").asString();
			int startLine = coordinate(evidence.path("startLine"));
			int startColumn = coordinate(evidence.path("startColumn"));
			int endLine = coordinate(evidence.path("endLine"));
			int endColumn = coordinate(evidence.path("endColumn"));
			if (!FACT_KINDS.contains(kind) || !FINGERPRINT.matcher(fact.path("fingerprint").asString()).matches()
					|| !sha.equals(evidence.path("sha").asString()) || !path.equals(evidence.path("path").asString())
					|| symbol.isEmpty() || !symbol.equals(evidence.path("symbol").asString())
					|| !inSource(lines, startLine, startColumn) || !inSource(lines, endLine, endColumn)
					|| endLine < startLine || (endLine == startLine && endColumn <= startColumn)) {
				return new VerifiedSide(true, false, Map.of());
			}
			String safeSymbol = SYMBOL.matcher(symbol).matches() ? symbol : null;
			var locator = new JavaScriptFactLocator(kind, sha, path, safeSymbol, startLine, startColumn, endLine, endColumn);
			verified.put(fact, locator);
		}
		return new VerifiedSide(true, true, verified);
	}

	private static String failureReason(JsonNode row) {
		for (JsonNode code : List.of(row.path("before").path("reason"), row.path("after").path("reason"),
				row.path("diagnostics").path(0).path("code"))) {
			if (PARSER_REASONS.contains(code.asString())) {
				return code.asString();
			}
		}
		return "UNVERIFIED_STRUCTURAL_EVIDENCE";
	}

	private static int coordinate(JsonNode value) {
		return value.isIntegralNumber() && value.canConvertToInt() ? value.asInt() : 0;
	}

	private static boolean inSource(String[] lines, int line, int column) {
		return line > 0 && line <= lines.length && column > 0 && column <= lines[line - 1].length() + 1;
	}

	private static boolean hasProof(Side side, SideRole role, String sha, Map<ProofKey, SnapshotProof> proofs) {
		SnapshotProof proof = proofs.get(new ProofKey(role, side.path()));
		if (proof == null || !sha.equals(side.snapshot().sha()) || !side.snapshot().equals(proof.provenance().snapshot())) {
			return false;
		}
		if (side instanceof Present present) {
			return proof.provenance().presence() == SidePresence.PRESENT
					&& present.source().sourceContent() != null
					&& proof.exactDecodedSource().filter(present.source().sourceContent()::equals).isPresent();
		}
		return side instanceof Absent && proof.provenance().presence() == SidePresence.ABSENT
				&& proof.exactDecodedSource().isEmpty();
	}

	private static String source(Side side) {
		return side instanceof Present present ? present.source().sourceContent() : null;
	}

	private static int byteCount(String text) {
		return text == null ? 0 : text.getBytes(StandardCharsets.UTF_8).length;
	}

	private static String fingerprint(String text) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException unavailable) {
			throw new IllegalStateException("SHA-256 unavailable", unavailable);
		}
	}

	private static boolean isJavaScript(String path) {
		return path != null && (path.endsWith(".js") || path.endsWith(".jsx"));
	}

	private static boolean safePath(String path) {
		return path.length() <= 256 && !UNSAFE_PATH_CHAR.matcher(path).find()
				&& Arrays.stream(path.split("/", -1)).noneMatch(
						part -> part.isEmpty() || ".".equals(part) || "..".equals(part));
	}

	private static String classification(String path) {
		return TEST_PATH.matcher(path).find() ? "TEST" : "PRODUCTION";
	}

	private static JavaScriptFileDiagnostic incomplete(String path, String reason) {
		return new JavaScriptFileDiagnostic(safePath(path) ? path : null, classification(path), false, false,
				"INCOMPLETE", reason, 0, List.of());
	}

	private static JavaScriptProjectionDiagnostic summary(String base, String head, int count, String failure,
			List<JavaScriptFileDiagnostic> diagnostics) {
		int parsed = (int) diagnostics.stream().filter(JavaScriptFileDiagnostic::parsed).count();
		int verified = (int) diagnostics.stream().filter(JavaScriptFileDiagnostic::verifiedStructural).count();
		String status = failure != null ? failure : verified == count ? "STRUCTURAL_VERIFIED" : "INCOMPLETE";
		return new JavaScriptProjectionDiagnostic("JS_AST_PROJECTION", base, head, count, parsed, verified,
				status, "INCOMPLETE", diagnostics);
	}

	private record ProofKey(SideRole role, String path) {
	}

	private record VerifiedSide(boolean parsed, boolean valid, Map<JsonNode, JavaScriptFactLocator> facts) {
	}

	private static final class ProjectionFailure extends Exception {
		private final String reason;

		private ProjectionFailure(String reason) {
			this.reason = reason;
		}
	}
}
