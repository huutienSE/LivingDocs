package com.livingdocs.analysis.adapter;

import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bidirectional codec bridging S03 canonical target identifiers ({@code PULL_REQUEST + refs/pull/{N}/head},
 * {@code TRACKED_BRANCH + refs/heads/...}) with S02 wire contracts ({@code PR + {N}}, {@code TRACKED_BRANCH|BRANCH + refs/heads/...}).
 */
public final class S02TargetRefCodec {

	private static final String BRANCH_PREFIX = "refs/heads/";
	private static final Pattern CANONICAL_PR_REF = Pattern.compile("^refs/pull/([1-9][0-9]{0,9})/head$");
	private static final Pattern WIRE_PR_REF = Pattern.compile("^[1-9][0-9]{0,9}$");
	private static final String MAX_PR_NUMBER = Integer.toString(Integer.MAX_VALUE);

	private S02TargetRefCodec() {
	}

	public record S02WireTarget(String targetKind, String targetRef) {
	}

	public record CanonicalTarget(TargetKind targetKind, String targetRef) {
	}

	public static S02WireTarget toS02Wire(TargetKind targetKind, String targetRef) {
		Objects.requireNonNull(targetKind, "targetKind");
		Objects.requireNonNull(targetRef, "targetRef");
		return switch (targetKind) {
			case PULL_REQUEST -> {
				Matcher matcher = CANONICAL_PR_REF.matcher(targetRef);
				if (!matcher.matches() || !isWithinIntRange(matcher.group(1))) {
					throw new IllegalArgumentException("Invalid S03 PULL_REQUEST targetRef: " + targetRef);
				}
				yield new S02WireTarget("PR", matcher.group(1));
			}
			case TRACKED_BRANCH -> {
				if (!isValidBranchRef(targetRef)) {
					throw new IllegalArgumentException("Invalid S03 TRACKED_BRANCH targetRef: " + targetRef);
				}
				yield new S02WireTarget("TRACKED_BRANCH", targetRef);
			}
		};
	}

	public static CanonicalTarget fromS02Wire(String wireKind, String wireRef) {
		if (wireKind == null || wireRef == null) {
			throw new IllegalArgumentException("S02 targetKind and targetRef must not be null");
		}
		return switch (wireKind) {
			case "PR" -> {
				if (!WIRE_PR_REF.matcher(wireRef).matches() || !isWithinIntRange(wireRef)) {
					throw new IllegalArgumentException("Invalid S02 PR targetRef: " + wireRef);
				}
				yield new CanonicalTarget(TargetKind.PULL_REQUEST, "refs/pull/" + wireRef + "/head");
			}
			case "TRACKED_BRANCH", "BRANCH" -> {
				if (!isValidBranchRef(wireRef)) {
					throw new IllegalArgumentException("Invalid S02 branch targetRef: " + wireRef);
				}
				yield new CanonicalTarget(TargetKind.TRACKED_BRANCH, wireRef);
			}
			default -> throw new IllegalArgumentException("Unsupported S02 targetKind: " + wireKind);
		};
	}

	public static boolean isValidBranchRef(String ref) {
		if (ref == null || ref.length() > 512 || !ref.startsWith(BRANCH_PREFIX)
				|| ref.length() == BRANCH_PREFIX.length()
				|| ref.contains("..") || ref.contains("@{") || ref.endsWith(".") || ref.endsWith("/")) {
			return false;
		}
		for (int i = 0; i < ref.length(); i++) {
			char c = ref.charAt(i);
			if (c <= 32 || c == 127 || "~^:?*[\\".indexOf(c) >= 0) {
				return false;
			}
		}
		for (String part : ref.split("/", -1)) {
			if (part.isEmpty() || part.startsWith(".") || part.endsWith(".lock")) {
				return false;
			}
		}
		return true;
	}

	private static boolean isWithinIntRange(String digits) {
		return digits.length() < MAX_PR_NUMBER.length()
				|| (digits.length() == MAX_PR_NUMBER.length() && digits.compareTo(MAX_PR_NUMBER) <= 0);
	}
}
