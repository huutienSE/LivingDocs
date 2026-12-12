package com.livingdocs.analysis.service.impl;

import com.livingdocs.analysis.adapter.C2DocumentMappingAdapter;
import com.livingdocs.analysis.adapter.DocumentSourceVerifier;
import com.livingdocs.analysis.client.C2HttpModels.MappingMatch;
import com.livingdocs.analysis.diff.StructuralDiff;
import com.livingdocs.analysis.diff.StructuralDiffInput;
import com.livingdocs.analysis.diff.StructuralDiffInput.FileAssociation;
import com.livingdocs.analysis.diff.StructuralDiffInput.Intent;
import com.livingdocs.analysis.dto.request.RevalidationImpactRequest;
import com.livingdocs.analysis.dto.request.RevalidationImpactRequest.SourceLink;
import com.livingdocs.analysis.dto.response.RevalidationImpactResponse;
import com.livingdocs.analysis.dto.response.RevalidationImpactResponse.Outcome;
import com.livingdocs.analysis.dto.response.RevalidationImpactResponse.RevalidationEvidenceRef;
import com.livingdocs.analysis.evidence.SourceEvidenceMapper;
import com.livingdocs.analysis.evidence.SourceEvidenceMapper.EvidenceInput;
import com.livingdocs.analysis.evidence.SourceEvidenceMapper.EvidenceStatus;
import com.livingdocs.analysis.impact.ImpactClassifier;
import com.livingdocs.analysis.impact.ImpactClassifier.AssessmentContext;
import com.livingdocs.analysis.impact.ImpactClassifier.ImpactClassificationInput;
import com.livingdocs.analysis.impact.ImpactClassifier.ImpactOutcome;
import com.livingdocs.analysis.impact.ImpactClassifier.ReportProcessingStatus;
import com.livingdocs.analysis.impact.ImpactClassifier.ScopeCompleteness;
import com.livingdocs.analysis.model.C2Models.DependencyFailure;
import com.livingdocs.analysis.port.DocumentMappingPort.MappingLookupStatus;
import com.livingdocs.analysis.port.SourceAuthorityPort;
import com.livingdocs.analysis.port.SourceAuthorityPort.ResolutionStatus;
import com.livingdocs.analysis.port.SourceAuthorityPort.SnapshotResolutionRequest;
import com.livingdocs.analysis.service.RevalidationImpactService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class RevalidationImpactServiceImpl implements RevalidationImpactService {
	private final DocumentSourceVerifier verifier;
	private final Optional<SourceAuthorityPort> authority;
	private final StructuralDiff diff = new StructuralDiff();
	private final ImpactClassifier classifier = new ImpactClassifier();
	private final SourceEvidenceMapper mapper = new SourceEvidenceMapper();

	@Override
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	public RevalidationImpactResponse evaluate(RevalidationImpactRequest request) {
		String head = request.getCurrentHeadSha();
		try {
			var receipt = verifier.verify(request.getTenantId(), request.getWorkspaceId(),
					request.getRepositoryConnectionId(), request.getTargetKind(), request.getTargetRef(), head);
			if (head.equals(request.getBoundSha())) {
				return new RevalidationImpactResponse(Outcome.NO_RELEVANT_IMPACT, head,
						EvidenceStatus.VERIFIED, "UNCHANGED_SHA", List.of());
			}
			if (request.getSourceLinks().isEmpty() || authority.isEmpty()) {
				return incomplete(head, "MISSING_SCOPE");
			}
			var result = compare(request, receipt.configRevision(), authority.get());
			return receipt.expiresAt().isAfter(Instant.now()) ? result : incomplete(head, "EXPIRED_RECEIPT");
		} catch (DependencyFailure unavailable) {
			return new RevalidationImpactResponse(Outcome.INCONCLUSIVE, head, EvidenceStatus.REJECTED,
					"SOURCE_" + unavailable.getOutcome().name(), List.of());
		}
	}

	private RevalidationImpactResponse compare(RevalidationImpactRequest request, String config, SourceAuthorityPort port) {
		var head = request.getCurrentHeadSha();
		var before = Optional.of(request.getBoundSha());
		var repo = request.getRepositoryConnectionId().toString();
		var intent = Intent.REVISION_COMPARISON;
		var resolved = port.resolveSnapshots(new SnapshotResolutionRequest(request.getTenantId(), request.getWorkspaceId(),
				request.getRepositoryConnectionId(), request.getTargetKind(), request.getTargetRef(), intent, before, head, config));
		var pairs = resolved.snapshotPairs();
		if (resolved.status() != ResolutionStatus.RESOLVED || resolved.scopeManifest().filter(m ->
				m.repository().equals(repo) && m.targetKind() == request.getTargetKind()
				&& m.targetRef().equals(request.getTargetRef()) && m.intent() == intent
				&& m.authoritativeTargetSha().equals(head) && m.comparisonBeforeSha().equals(before)
				&& m.eligibleFileCount() == pairs.size()).isEmpty()) {
			return incomplete(head, "INCOMPLETE_SNAPSHOT");
		}
		var context = new AssessmentContext(request.getTenantId().toString(), request.getWorkspaceId().toString(),
				repo, request.getTargetKind(), request.getTargetRef(), request.getDocumentVersionId().toString(),
				request.getCorrelationId(), Optional.of(config), head, before, intent,
				pairs.isEmpty() ? ScopeCompleteness.EMPTY_VERIFIED : ScopeCompleteness.COMPLETE, false, resolved.scopeManifest());
		var diffs = pairs.stream().map(pair -> diff.compare(new StructuralDiffInput(repo, intent, pair.beforeSide(),
				pair.afterOrTargetSide(), pair.explicitAssociation().map(a -> new FileAssociation(a.beforePath(), a.afterPath())))))
				.toList();

		// Inline links describe exactly this version. Never query S04 or start an analysis job.
		var keys = ImpactClassifier.buildLookupKeys(context, diffs);
		var paths = keys.stream().map(k -> k.path()).collect(Collectors.toSet());
		var matches = request.getSourceLinks().stream().filter(link -> paths.contains(link.getSourcePath()))
				.map(link -> match(request, link)).toList();
		var mapping = C2DocumentMappingAdapter.matchLinks(context, keys, matches, false);
		var report = classifier.classify(new ImpactClassificationInput(context, diffs, mapping.responses(),
				List.of(), resolved.controlledExports(), List.of()));
		var evidence = mapper.map(new EvidenceInput(Optional.of(context), report, diffs, resolved.snapshotProofs(),
				mapping.responses(), List.of(), resolved.scopeManifest().stream().toList(), List.of(), resolved.controlledExports()));
		var links = request.getSourceLinks().stream().collect(Collectors.toMap(l -> l.getSourceLinkId().toString(), l -> l));
		var refs = evidence.findings().stream().flatMap(f -> f.witnesses().stream()
				.flatMap(w -> w.documentRef().stream()).map(ref -> links.get(ref.bindingId()))
				.filter(java.util.Objects::nonNull).map(link -> new RevalidationEvidenceRef(link.getSourcePath(),
						link.getSymbol(), f.outcome(), f.classification().map(Enum::name).orElse("NONE")))).distinct().toList();
		if (evidence.findings().stream().anyMatch(f -> f.outcome() == ImpactOutcome.ACTIONABLE)) {
			return new RevalidationImpactResponse(Outcome.RELEVANT_IMPACT, head, evidence.status(), "ACTIONABLE", refs);
		}
		boolean verified = mapping.status() == MappingLookupStatus.COMPLETE
				&& evidence.status() == EvidenceStatus.VERIFIED
				&& evidence.processingStatus().orElse(ReportProcessingStatus.FAILED) == ReportProcessingStatus.COMPLETE
				&& evidence.overallOutcome().orElse(ImpactOutcome.INCONCLUSIVE) == ImpactOutcome.NO_IMPACT
				&& evidence.coverage().filter(c -> c.completeCoverage()).isPresent()
				&& evidence.findings().stream().allMatch(f -> f.status() == EvidenceStatus.VERIFIED
						&& f.outcome() == ImpactOutcome.NO_IMPACT);
		if (!verified) {
			return incomplete(head, "INCOMPLETE_EVIDENCE");
		}
		return new RevalidationImpactResponse(Outcome.NO_RELEVANT_IMPACT, head, EvidenceStatus.VERIFIED, "NO_IMPACT", refs);
	}

	private static MappingMatch match(RevalidationImpactRequest request, SourceLink link) {
		var match = new MappingMatch();
		match.setDocumentId(request.getDocumentId());
		match.setDocumentVersionId(request.getDocumentVersionId());
		match.setVersionState("NEEDS_REVALIDATION");
		match.setSourceLinkId(link.getSourceLinkId());
		match.setSourceSha(request.getBoundSha());
		match.setSourcePath(link.getSourcePath());
		match.setSymbol(link.getSymbol());
		match.setSectionRef(link.getSectionRef());
		return match;
	}

	private static RevalidationImpactResponse incomplete(String head, String reason) {
		return new RevalidationImpactResponse(Outcome.INCONCLUSIVE, head, EvidenceStatus.PARTIAL, reason, List.of());
	}
}
