package com.livingdocs.analysis.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.livingdocs.analysis.adapter.S02TargetRefCodec.CanonicalTarget;
import com.livingdocs.analysis.adapter.S02TargetRefCodec.S02WireTarget;
import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class S02TargetRefCodecTest {

	@Test
	void translatesPullRequestRefsBidirectionally() {
		S02WireTarget wire = S02TargetRefCodec.toS02Wire(TargetKind.PULL_REQUEST, "refs/pull/42/head");
		assertThat(wire.targetKind()).isEqualTo("PR");
		assertThat(wire.targetRef()).isEqualTo("42");

		CanonicalTarget canonical = S02TargetRefCodec.fromS02Wire("PR", "42");
		assertThat(canonical.targetKind()).isEqualTo(TargetKind.PULL_REQUEST);
		assertThat(canonical.targetRef()).isEqualTo("refs/pull/42/head");
	}

	@Test
	void translatesTrackedBranchRefsAndAcceptsLegacyBranchWireKind() {
		S02WireTarget wire = S02TargetRefCodec.toS02Wire(TargetKind.TRACKED_BRANCH, "refs/heads/release/v1.0");
		assertThat(wire.targetKind()).isEqualTo("TRACKED_BRANCH");
		assertThat(wire.targetRef()).isEqualTo("refs/heads/release/v1.0");

		assertThat(S02TargetRefCodec.fromS02Wire("TRACKED_BRANCH", "refs/heads/main"))
				.isEqualTo(new CanonicalTarget(TargetKind.TRACKED_BRANCH, "refs/heads/main"));
		assertThat(S02TargetRefCodec.fromS02Wire("BRANCH", "refs/heads/main"))
				.isEqualTo(new CanonicalTarget(TargetKind.TRACKED_BRANCH, "refs/heads/main"));
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"", "42", "refs/pull/0/head", "refs/pull/-1/head", "refs/pull/42/merge",
			"refs/pull/9999999999/head", "refs/heads/main"
	})
	void rejectsInvalidPullRequestCanonicalRefs(String badRef) {
		assertThatThrownBy(() -> S02TargetRefCodec.toS02Wire(TargetKind.PULL_REQUEST, badRef))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"", "main", "refs/heads/", "refs/heads/a..b", "refs/heads/a@{b}",
			"refs/heads/feat.lock", "refs/heads/feat/", "refs/heads/.hidden", "refs/heads/with space"
	})
	void rejectsInvalidTrackedBranchRefs(String badRef) {
		assertThatThrownBy(() -> S02TargetRefCodec.toS02Wire(TargetKind.TRACKED_BRANCH, badRef))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void rejectsInvalidWireTargets() {
		assertThatThrownBy(() -> S02TargetRefCodec.fromS02Wire("PR", "0"))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> S02TargetRefCodec.fromS02Wire("PR", "9999999999"))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> S02TargetRefCodec.fromS02Wire("TAG", "refs/tags/v1"))
				.isInstanceOf(IllegalArgumentException.class);
		assertThatThrownBy(() -> S02TargetRefCodec.fromS02Wire(null, "refs/heads/main"))
				.isInstanceOf(IllegalArgumentException.class);
	}
}
