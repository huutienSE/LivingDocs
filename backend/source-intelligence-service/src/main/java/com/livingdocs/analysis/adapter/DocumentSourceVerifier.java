package com.livingdocs.analysis.adapter;

import com.livingdocs.analysis.client.C2SnapshotClient;
import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import com.livingdocs.analysis.model.C2Models.DependencyFailure;
import com.livingdocs.analysis.model.C2Models.Outcome;
import com.livingdocs.analysis.model.C2Models.Target;
import com.livingdocs.analysis.port.SourceAuthorityPort;
import com.livingdocs.analysis.port.SourceAuthorityPort.CurrentnessCheckRequest;
import com.livingdocs.analysis.port.SourceAuthorityPort.ValidationReceipt;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Resolve the S02 configuration at the pinned head, then require a fresh API-070 receipt. */
@Component
@RequiredArgsConstructor
public class DocumentSourceVerifier {
	private final Optional<C2SnapshotClient> client;
	private final Optional<SourceAuthorityPort> authority;

	public ValidationReceipt verify(UUID tenant, UUID workspace, UUID repository,
			TargetKind kind, String ref, String sha) {
		var wire = S02TargetRefCodec.toS02Wire(kind, ref);
		var target = new Target(tenant, workspace, repository, wire.targetKind(), wire.targetRef(), null, sha);
		var snapshot = client.orElseThrow(() -> new DependencyFailure(Outcome.UNAVAILABLE)).resolve(target);
		if (snapshot == null || !tenant.equals(snapshot.getTenantId()) || !workspace.equals(snapshot.getWorkspaceId())
				|| !repository.equals(snapshot.getRepositoryConnectionId())
				|| !wire.targetKind().equals(snapshot.getTargetKind()) || !wire.targetRef().equals(snapshot.getTargetRef())
				|| snapshot.getConfigRevision() == null || snapshot.getConfigRevision().isBlank()) {
			throw new DependencyFailure(Outcome.INCONCLUSIVE);
		}
		if (!"PRESENT".equals(snapshot.getTargetState()) || !sha.equals(snapshot.getResolvedSha())) {
			throw new DependencyFailure(Outcome.STALE);
		}
		var result = authority.orElseThrow(() -> new DependencyFailure(Outcome.UNAVAILABLE))
				.validateCurrentness(new CurrentnessCheckRequest(tenant, workspace, repository,
						kind, ref, sha, snapshot.getConfigRevision()));
		return switch (result.verdict()) {
			case CURRENT -> result.receipt().filter(r -> tenant.equals(r.tenantId())
					&& repository.equals(r.repositoryConnectionId()) && kind == r.targetKind()
					&& ref.equals(r.targetRef()) && sha.equals(r.validatedHeadSha())
					&& snapshot.getConfigRevision().equals(r.configRevision()) && r.expiresAt().isAfter(Instant.now()))
					.orElseThrow(() -> new DependencyFailure(Outcome.INCONCLUSIVE));
			case STALE -> throw new DependencyFailure(Outcome.STALE);
			case DENIED -> throw new DependencyFailure(Outcome.DENIED);
			case UNKNOWN -> throw new DependencyFailure(Outcome.UNAVAILABLE);
		};
	}
}
