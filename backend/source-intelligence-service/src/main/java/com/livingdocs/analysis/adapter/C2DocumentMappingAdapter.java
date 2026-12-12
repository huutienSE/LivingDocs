package com.livingdocs.analysis.adapter;

import com.livingdocs.analysis.adapter.S02TargetRefCodec.S02WireTarget;
import com.livingdocs.analysis.ast.JavaParseResult.SymbolKey;
import com.livingdocs.analysis.ast.JavaStructuralRepresentation;
import com.livingdocs.analysis.client.C2HttpModels.MappingMatch;
import com.livingdocs.analysis.client.C2HttpModels.MappingPage;
import com.livingdocs.analysis.client.C2SnapshotClient;
import com.livingdocs.analysis.diff.StructuralDiff.SideRole;
import com.livingdocs.analysis.impact.ImpactClassifier.AssessmentContext;
import com.livingdocs.analysis.impact.ImpactClassifier.BindingGranularity;
import com.livingdocs.analysis.impact.ImpactClassifier.ClaimVerdict;
import com.livingdocs.analysis.impact.ImpactClassifier.DocumentBinding;
import com.livingdocs.analysis.impact.ImpactClassifier.DocumentClaim;
import com.livingdocs.analysis.impact.ImpactClassifier.DocumentLookupKey;
import com.livingdocs.analysis.impact.ImpactClassifier.DocumentLookupResponse;
import com.livingdocs.analysis.impact.ImpactClassifier.LookupCompleteness;
import com.livingdocs.analysis.impact.ImpactClassifier.LookupGranularity;
import com.livingdocs.analysis.model.C2Models.DependencyFailure;
import com.livingdocs.analysis.model.C2Models.Outcome;
import com.livingdocs.analysis.model.C2Models.Target;
import com.livingdocs.analysis.port.DocumentMappingPort;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Live {@link DocumentMappingPort} backed by S04 {@code API-171} via {@link C2SnapshotClient}.
 * Maps pinned S04 {@code MatchedLink} rows to honest S03 {@link DocumentBinding}/{@link DocumentClaim} objects (Lệch #2).
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "livingdocs.c2.enabled", havingValue = "true")
public class C2DocumentMappingAdapter implements DocumentMappingPort {

	private static final int PATH_BATCH_SIZE = 100;
	private static final Set<String> ALLOWED_VERSION_STATES = Set.of(
			"DRAFT", "IN_REVIEW", "APPROVED", "PUBLISHED", "NEEDS_REVALIDATION");

	private final C2SnapshotClient c2Client;

	@Override
	public MappingLookupResult lookupBySourceKeys(MappingLookupRequest request) {
		Objects.requireNonNull(request, "request");
		List<DocumentLookupKey> keys = request.lookupKeys();
		if (keys.isEmpty()) {
			return new MappingLookupResult(MappingLookupStatus.COMPLETE, List.of(), Optional.empty());
		}

		AssessmentContext ctx = request.context();
		UUID tenantId = UUID.fromString(ctx.tenantId());
		UUID workspaceId = UUID.fromString(ctx.workspaceId());
		UUID repositoryId = UUID.fromString(ctx.repository());
		S02WireTarget wireTarget;
		try {
			wireTarget = S02TargetRefCodec.toS02Wire(ctx.targetKind(), ctx.targetRef());
		} catch (IllegalArgumentException invalid) {
			return new MappingLookupResult(MappingLookupStatus.DENIED, List.of(), Optional.of("INVALID_TARGET_REF"));
		}

		Target target = new Target(
				tenantId,
				workspaceId,
				repositoryId,
				wireTarget.targetKind(),
				wireTarget.targetRef(),
				ctx.comparisonBeforeSha().orElse(null),
				ctx.authoritativeTargetSha());

		Set<String> uniquePaths = new LinkedHashSet<>();
		for (DocumentLookupKey key : keys) {
			uniquePaths.add(key.path());
		}
		List<String> pathList = new ArrayList<>(uniquePaths);

		String expectedFingerprint = null;
		boolean anyIncomplete = false;
		Set<UUID> seenLinkIds = new LinkedHashSet<>();
		List<MappingMatch> allMatches = new ArrayList<>();

		try {
			for (int offset = 0; offset < pathList.size(); offset += PATH_BATCH_SIZE) {
				List<String> batch = pathList.subList(offset, Math.min(offset + PATH_BATCH_SIZE, pathList.size()));
				boolean batchCompleted = false;
				for (int page = 0; page < c2Client.maxPages(); page++) {
					MappingPage pageDto = c2Client.mapping(target, batch, page);
					if (!isValidMappingPage(repositoryId, pageDto, page)) {
						return new MappingLookupResult(
								MappingLookupStatus.INCOMPLETE, List.of(), Optional.of("S04_MAPPING_CONTRACT_INVALID"));
					}
					if (expectedFingerprint == null) {
						expectedFingerprint = pageDto.getMappingFingerprint();
					} else if (!expectedFingerprint.equals(pageDto.getMappingFingerprint())) {
						anyIncomplete = true;
					}
					if (!"COMPLETE".equals(pageDto.getStatus())
							|| (pageDto.getIncompleteVersionCount() != null && pageDto.getIncompleteVersionCount() > 0)) {
						anyIncomplete = true;
					}

					for (MappingMatch match : pageDto.getMatches()) {
						if (!isValidMatch(match, batch)) {
							anyIncomplete = true;
							continue;
						}
						if (match.getSourceSha() == null || match.getSourceSha().isBlank()) {
							anyIncomplete = true;
							continue;
						}
						if (seenLinkIds.add(match.getSourceLinkId())) {
							allMatches.add(match);
						}
					}

					if (!Boolean.TRUE.equals(pageDto.getHasMore())) {
						batchCompleted = true;
						break;
					}
				}
				if (!batchCompleted) {
					anyIncomplete = true;
				}
			}
		} catch (DependencyFailure failure) {
			MappingLookupStatus status = switch (failure.getOutcome()) {
				case DENIED -> MappingLookupStatus.DENIED;
				case INCONCLUSIVE -> MappingLookupStatus.INCOMPLETE;
				default -> MappingLookupStatus.UNAVAILABLE;
			};
			String reason = failure.getReasonCode() != null
					? failure.getReasonCode()
					: "S04_" + failure.getOutcome().name();
			return new MappingLookupResult(status, List.of(), Optional.of(reason));
		}

		return matchLinks(ctx, keys, allMatches, anyIncomplete);
	}

	/** The same binding and ambiguity rules apply to inline S04 links and reverse lookup. */
	public static MappingLookupResult matchLinks(AssessmentContext ctx, List<DocumentLookupKey> keys,
			List<MappingMatch> allMatches, boolean anyIncomplete) {
		Map<String, List<DocumentLookupKey>> fileKeysByPath = new LinkedHashMap<>();
		Map<String, List<DocumentLookupKey>> symbolKeysByPath = new LinkedHashMap<>();
		for (DocumentLookupKey key : keys) {
			if (key.granularity() == LookupGranularity.FILE) {
				fileKeysByPath.computeIfAbsent(key.path(), k -> new ArrayList<>()).add(key);
			} else {
				symbolKeysByPath.computeIfAbsent(key.path(), k -> new ArrayList<>()).add(key);
			}
		}

		Map<DocumentLookupKey, List<DocumentBinding>> bindingsByKey = new LinkedHashMap<>();
		Set<DocumentLookupKey> ambiguousKeys = new LinkedHashSet<>();
		for (DocumentLookupKey key : keys) {
			bindingsByKey.put(key, new ArrayList<>());
		}

		for (MappingMatch match : allMatches) {
			boolean symbolSpecific = match.getSymbol() != null && !match.getSymbol().isBlank();
			if (!symbolSpecific) {
				List<DocumentLookupKey> targets = fileKeysByPath.getOrDefault(match.getSourcePath(), List.of());
				for (DocumentLookupKey key : targets) {
					bindingsByKey.get(key).add(toDocumentBinding(ctx, key, match, BindingGranularity.FILE_ONLY));
				}
			} else {
				List<DocumentLookupKey> candidates = symbolKeysByPath.getOrDefault(match.getSourcePath(), List.of());
				List<DocumentLookupKey> matched = findMatchingSymbolKeys(candidates, match.getSymbol());
				if (matched.isEmpty()) {
					// If caller asked for symbol lookups on this path and none matched cleanly, stay conservative.
					anyIncomplete = true;
					ambiguousKeys.addAll(candidates);
				} else {
					for (DocumentLookupKey key : matched) {
						bindingsByKey.get(key).add(toDocumentBinding(ctx, key, match, BindingGranularity.EXACT_SYMBOL));
					}
				}
			}
		}

		List<DocumentLookupResponse> responses = new ArrayList<>(keys.size());
		for (DocumentLookupKey key : keys) {
			boolean keyIncomplete = anyIncomplete || ambiguousKeys.contains(key);
			LookupCompleteness completeness = keyIncomplete ? LookupCompleteness.INCOMPLETE : LookupCompleteness.COMPLETE;
			responses.add(new DocumentLookupResponse(
					key,
					completeness,
					bindingsByKey.get(key),
					keyIncomplete ? Optional.of("S04_INCOMPLETE_MAPPING") : Optional.empty()));
		}

		MappingLookupStatus overall = anyIncomplete ? MappingLookupStatus.INCOMPLETE : MappingLookupStatus.COMPLETE;
		return new MappingLookupResult(
				overall,
				responses,
				anyIncomplete ? Optional.of("S04_INCOMPLETE_MAPPING") : Optional.empty());
	}

	private static DocumentBinding toDocumentBinding(
			AssessmentContext ctx,
			DocumentLookupKey key,
			MappingMatch match,
			BindingGranularity granularity) {
		String documentId = match.getDocumentId().toString();
		String documentVersion = match.getDocumentVersionId().toString();
		String bindingId = match.getSourceLinkId().toString();
		String claimId = "link:" + match.getSourceLinkId();
		Optional<String> sectionRef = Optional.ofNullable(match.getSectionRef())
				.map(String::trim)
				.filter(s -> !s.isEmpty());
		String term = granularity == BindingGranularity.EXACT_SYMBOL && match.getSymbol() != null && !match.getSymbol().isBlank()
				? match.getSymbol().trim()
				: sectionRef.orElse(match.getSourcePath());
		ClaimVerdict verdict = (key.sideRole() == SideRole.BEFORE && granularity == BindingGranularity.FILE_ONLY)
				? ClaimVerdict.REFERENCED_ENTITY_REQUIRED
				: ClaimVerdict.POTENTIAL_MISMATCH_INITIAL_ONLY;
		String rationale = "Matched pinned S04 source link " + bindingId + " (" + match.getVersionState() + ")";

		DocumentClaim claim = new DocumentClaim(
				claimId,
				documentId,
				documentVersion,
				match.getSourceSha(),
				ctx.authoritativeTargetSha(),
				term,
				match.getSourcePath(),
				granularity == BindingGranularity.EXACT_SYMBOL ? key.symbolKey() : Optional.empty(),
				Optional.empty(),
				verdict,
				rationale,
				Optional.empty());

		return new DocumentBinding(
				ctx.tenantId(),
				ctx.workspaceId(),
				ctx.repository(),
				documentId,
				documentVersion,
				match.getSourceSha(),
				bindingId,
				granularity,
				match.getSourcePath(),
				granularity == BindingGranularity.EXACT_SYMBOL ? key.symbolKey() : Optional.empty(),
				sectionRef,
				List.of(claim));
	}

	private static List<DocumentLookupKey> findMatchingSymbolKeys(
			List<DocumentLookupKey> candidates,
			String wireSymbol) {
		if (candidates.isEmpty()) {
			return List.of();
		}
		String trimmed = wireSymbol.trim();
		List<DocumentLookupKey> exact = new ArrayList<>();
		for (DocumentLookupKey key : candidates) {
			if (key.symbolKey().isPresent()
					&& JavaStructuralRepresentation.canonicalSymbolKey(key.symbolKey().get()).equals(trimmed)) {
				exact.add(key);
			}
		}
		if (!exact.isEmpty()) {
			return exact;
		}
		// Match common human/S04 formats (e.g. Owner.method(String) or Owner#method) only when unambiguous.
		List<DocumentLookupKey> friendlyMatches = new ArrayList<>();
		for (DocumentLookupKey key : candidates) {
			SymbolKey sym = key.symbolKey().orElse(null);
			if (sym != null && matchesFriendlySymbol(sym, trimmed)) {
				friendlyMatches.add(key);
			}
		}
		if (friendlyMatches.size() == 1) {
			return friendlyMatches;
		}
		// Allow multiple matches across different SideRole for the exact same SymbolKey.
		if (friendlyMatches.size() > 1 && friendlyMatches.stream()
				.map(k -> k.symbolKey().orElseThrow())
				.distinct()
				.count() == 1) {
			return friendlyMatches;
		}
		return List.of();
	}

	private static boolean matchesFriendlySymbol(SymbolKey sym, String wireSymbol) {
		String ownerPrefix = sym.ownerTypes().isEmpty() ? "" : String.join(".", sym.ownerTypes());
		String dotForm = ownerPrefix.isEmpty() ? sym.name() : ownerPrefix + "." + sym.name();
		String hashForm = ownerPrefix.isEmpty() ? sym.name() : ownerPrefix + "#" + sym.name();
		if (wireSymbol.equals(sym.name()) || wireSymbol.equals(dotForm) || wireSymbol.equals(hashForm)) {
			return true;
		}
		int paren = wireSymbol.indexOf('(');
		if (paren > 0) {
			String base = wireSymbol.substring(0, paren);
			if (base.equals(sym.name()) || base.equals(dotForm) || base.equals(hashForm)) {
				String rawParams = wireSymbol.substring(paren + 1, wireSymbol.endsWith(")") ? wireSymbol.length() - 1 : wireSymbol.length());
				StringBuilder expectedParams = new StringBuilder();
				for (int i = 0; i < sym.parameterTypes().size(); i++) {
					if (i > 0) {
						expectedParams.append(',');
					}
					var p = sym.parameterTypes().get(i);
					expectedParams.append(String.join(" ", p.tokens()));
					if (p.varargs()) {
						expectedParams.append("...");
					}
				}
				return rawParams.replace(", ", ",").equals(expectedParams.toString());
			}
		}
		return false;
	}

	private static boolean isValidMappingPage(UUID expectedRepoId, MappingPage page, int expectedPage) {
		return page != null
				&& expectedRepoId.equals(page.getRepositoryConnectionId())
				&& Objects.equals(expectedPage, page.getPage())
				&& page.getMatches() != null
				&& page.getMappingFingerprint() != null
				&& page.getMappingFingerprint().matches("[0-9a-f]{64}")
				&& page.getEvaluatedVersionCount() != null
				&& page.getEvaluatedVersionCount() >= 0
				&& ("COMPLETE".equals(page.getStatus()) || "PARTIAL".equals(page.getStatus()));
	}

	private static boolean isValidMatch(MappingMatch match, List<String> requestedBatch) {
		return match != null
				&& match.getSourceLinkId() != null
				&& match.getDocumentId() != null
				&& match.getDocumentVersionId() != null
				&& match.getSourcePath() != null
				&& requestedBatch.contains(match.getSourcePath())
				&& "ACTIVE".equals(match.getDocumentStatus())
				&& ALLOWED_VERSION_STATES.contains(match.getVersionState());
	}
}
