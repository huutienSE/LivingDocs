package com.livingdocs.analysis.adapter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.livingdocs.analysis.ast.SourceInput;
import com.livingdocs.analysis.diff.StructuralDiff.SidePresence;
import com.livingdocs.analysis.diff.StructuralDiff.SideRole;
import com.livingdocs.analysis.diff.StructuralDiff.SnapshotProvenance;
import com.livingdocs.analysis.diff.StructuralDiffInput.Present;
import com.livingdocs.analysis.diff.StructuralDiffInput.SnapshotRef;
import com.livingdocs.analysis.evidence.SourceEvidenceMapper.SnapshotProof;
import com.livingdocs.analysis.port.SourceAuthorityPort.ResolutionStatus;
import com.livingdocs.analysis.port.SourceAuthorityPort.ResolvedSnapshotsResult;
import com.livingdocs.analysis.port.SourceAuthorityPort.SnapshotPair;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class JavaScriptProjectionAdapterTest {

	private static final String BASE = "a".repeat(40);
	private static final String HEAD = "b".repeat(40);
	private static final String PATH = "src/tests/Invoice.spec.jsx";
	private static final JsonMapper JSON = JsonMapper.builder().build();

	@TempDir
	Path temporary;

	@Test
	void returnsNoProjectionForJavaOnly() {
		var result = unavailable().project(BASE, HEAD, snapshots("src/Invoice.java", "before", "after", "before"));
		assertNull(result);
	}

	@Test
	void rejectsContentThatDoesNotMatchThePinnedSnapshotProof() {
		var result = unavailable().project(BASE, HEAD, snapshots(PATH, "before", "after", "other"));
		assertEquals(1, result.changedFiles());
		assertEquals(0, result.parsedFiles());
		assertEquals("UNSUPPORTED_OR_UNVERIFIED_SNAPSHOT", result.files().getFirst().reason());
		assertEquals("TEST", result.files().getFirst().classification());
	}

	@Test
	void unavailableProcessYieldsIncompleteWithoutSourceOrBehavioralClaims() {
		var result = unavailable().project(BASE, HEAD, snapshots(PATH, "sensitiveBefore", "sensitiveAfter", "sensitiveBefore"));
		assertEquals("PROJECTION_PROCESS_FAILED", result.files().getFirst().reason());
		assertEquals("INCOMPLETE", result.behavioralEvidence());
		assertEquals(0, result.verifiedStructuralFiles());
		assertFalse(JSON.writeValueAsString(result).contains("sensitive"));
	}

	@Test
	void realParserBindsSymbolsAndRangesWithoutExecutingSource() {
		var adapter = realParser();
		String before = "throw new Error('source must never execute');\nexport function Invoice() { return <span>old</span>; }";
		String after = "throw new Error('source must never execute');\nexport function Invoice() { return <span>new</span>; }";
		var result = adapter.project(BASE, HEAD, snapshots(PATH, before, after, before));

		assertEquals("STRUCTURAL_VERIFIED", result.status());
		assertEquals("INCOMPLETE", result.behavioralEvidence());
		assertEquals(1, result.parsedFiles());
		assertEquals(1, result.verifiedStructuralFiles());
		var file = result.files().getFirst();
		assertEquals("TEST", file.classification());
		var component = file.sampleChanges().stream().filter(change -> "COMPONENT".equals(change.after().kind()))
				.findFirst().orElseThrow();
		assertEquals("MODIFIED", component.change());
		assertEquals(BASE, component.before().sha());
		assertEquals(HEAD, component.after().sha());
		assertEquals(PATH, component.after().path());
		assertEquals("Invoice", component.after().symbol());
		assertEquals(2, component.after().startLine());
		assertEquals(8, component.after().startColumn());
		assertEquals(after.lines().toList().get(1).length() + 1, component.after().endColumn());
		assertFalse(JSON.writeValueAsString(result).contains("source must never execute"));
	}

	@Test
	void realParserReturnsIncompleteForInvalidSyntaxWithoutLeakingInput() {
		var adapter = realParser();
		String before = "export const sample = 1;";
		var result = adapter.project(BASE, HEAD, snapshots("src/sample.js", before, "export const (secret", before));
		assertEquals(0, result.parsedFiles());
		assertEquals(0, result.verifiedStructuralFiles());
		assertEquals("PARSE_ERROR", result.files().getFirst().reason());
		assertTrue(result.files().getFirst().sampleChanges().isEmpty());
		assertFalse(JSON.writeValueAsString(result).contains("secret"));
	}

	@Test
	void detectsARepositoryCallMovedFromEffectToEventWithPinnedDependency() {
		var adapter = realParser();
		String path = "src/screens/Invoice.jsx";
		String before = """
				import { useEffect } from 'react';
				import { invoice } from '../billing';
				export function Invoice() {
				    const load = () => invoice.open();
				    useEffect(() => load(), []);
				    return <button>Open</button>;
				}
				""";
		String after = """
				import { useEffect } from 'react';
				import { invoice } from '../billing';
				export function Invoice() {
				    const load = () => invoice.open();
				    useEffect(() => {}, []);
				    return <button onClick={load}>Open</button>;
				}
				""";
		var loaded = adapter.projectBehavior(BASE, HEAD, snapshots(path, before, after, before), (anchor, requested) -> {
			assertEquals(path, anchor);
			return requested.stream().flatMap(dependency -> {
				var content = dependency.equals("src/billing/index.js")
						? Optional.of("export const invoice = { open: () => 1 };") : Optional.<String>empty();
				return java.util.stream.Stream.of(
						dependency(new SnapshotRef("repo", BASE), SideRole.BEFORE, dependency, content),
						dependency(new SnapshotRef("repo", HEAD), SideRole.AFTER, dependency, content));
			}).toList();
		});
		assertEquals(1, loaded.changes().size());
		var change = loaded.changes().getFirst();
		assertEquals("invoice.open", change.symbol());
		assertEquals("REACT_EFFECT", change.before().value());
		assertEquals("JSX_CALLBACK", change.after().value());
		assertTrue(adapter.projectBehavior(BASE, HEAD, snapshots(path, before, after, before),
				(anchor, requested) -> List.of()).changes().isEmpty());
	}

	private static SnapshotProof dependency(SnapshotRef ref, SideRole side, String path, Optional<String> text) {
		return new SnapshotProof(side, new SnapshotProvenance(ref, path,
				text.isPresent() ? SidePresence.PRESENT : SidePresence.ABSENT,
				text.isEmpty() ? Optional.of("DEPENDENCY_NOT_FOUND") : Optional.empty(), Optional.empty()), text);
	}

	@Test
	void replaysPinnedChangedFilesWithSeparateDependencyProof() throws Exception {
		String fixture = System.getProperty("s03.js.replay", "");
		assumeTrue(!fixture.isBlank(), "Set s03.js.replay to a pinned comparison fixture");
		var input = JSON.readTree(Files.readAllBytes(Path.of(fixture)));
		var base = input.path("base");
		var head = input.path("head");
		var left = new SnapshotRef("repo", base.path("sha").asString());
		var right = new SnapshotRef("repo", head.path("sha").asString());
		var pairs = new java.util.ArrayList<SnapshotPair>();
		var proofs = new java.util.ArrayList<SnapshotProof>();
		for (var entry : input.path("paths")) {
			String path = entry.asString();
			var before = textOf(base, path);
			var after = textOf(head, path);
			proofs.add(dependency(left, SideRole.BEFORE, path, before));
			proofs.add(dependency(right, SideRole.AFTER, path, after));
			pairs.add(new SnapshotPair(Optional.of(side(left, path, before)), side(right, path, after), Optional.empty()));
		}
		var result = realParser().projectBehavior(left.sha(), right.sha(), new ResolvedSnapshotsResult(
				ResolutionStatus.RESOLVED, Optional.empty(), pairs, proofs, List.of(), Optional.empty()),
				(anchor, paths) -> paths.stream().flatMap(path -> java.util.stream.Stream.of(
						dependency(left, SideRole.BEFORE, path, textOf(base, path)),
						dependency(right, SideRole.AFTER, path, textOf(head, path)))).toList());
		long scripts = pairs.stream().filter(p -> p.afterOrTargetSide().path().matches(".*\\.jsx?")).count();
		assertEquals(scripts, result.diagnostic().verifiedStructuralFiles());
		assertEquals(1, result.changes().size(), result.changes()::toString);
		if (Boolean.getBoolean("s03.js.requireChain")) {
			var observations = result.changes().getFirst().observations();
			assertEquals(7, observations.size());
			assertTrue(observations.stream().allMatch(o -> o.at().sha().equals(right.sha())
					&& o.at().startLine() > 0 && o.at().endLine() >= o.at().startLine()));
		}
	}

	private static Optional<String> textOf(tools.jackson.databind.JsonNode snapshot, String path) {
		var value = snapshot.path("files").path(path);
		return value.isString() ? Optional.of(value.asString()) : Optional.empty();
	}

	private static com.livingdocs.analysis.diff.StructuralDiffInput.Side side(
			SnapshotRef ref, String path, Optional<String> source) {
		return source.<com.livingdocs.analysis.diff.StructuralDiffInput.Side>map(value -> new Present(ref, new SourceInput(path, value)))
				.orElseGet(() -> new com.livingdocs.analysis.diff.StructuralDiffInput.Absent(ref, path, "ABSENT_IN_FIXTURE"));
	}

	private JavaScriptProjectionAdapter unavailable() {
		return new JavaScriptProjectionAdapter(JSON, temporary.resolve("missing-node"), temporary.resolve("parser.mjs"));
	}

	private JavaScriptProjectionAdapter realParser() {
		String node = System.getProperty("s03.js.node", "");
		String script = System.getProperty("s03.js.script", "");
		assumeTrue(!node.isBlank() && !script.isBlank(),
				"Set s03.js.node and s03.js.script to a Node 24 binary and npm-ci parser directory");
		assertTrue(Files.isExecutable(Path.of(node)));
		assertTrue(Files.isRegularFile(Path.of(script)));
		return new JavaScriptProjectionAdapter(JSON, Path.of(node), Path.of(script));
	}

	private static ResolvedSnapshotsResult snapshots(String path, String before, String after, String pinnedBefore) {
		var base = new SnapshotRef("repo", BASE);
		var head = new SnapshotRef("repo", HEAD);
		var pair = new SnapshotPair(Optional.of(new Present(base, new SourceInput(path, before))),
				new Present(head, new SourceInput(path, after)), Optional.empty());
		return new ResolvedSnapshotsResult(ResolutionStatus.RESOLVED, Optional.empty(), List.of(pair), List.of(
				proof(base, SideRole.BEFORE, path, pinnedBefore), proof(head, SideRole.AFTER, path, after)),
				List.of(), Optional.empty());
	}

	private static SnapshotProof proof(SnapshotRef ref, SideRole role, String path, String text) {
		return new SnapshotProof(role, new SnapshotProvenance(ref, path, SidePresence.PRESENT,
				Optional.empty(), Optional.empty()), Optional.of(text));
	}
}
