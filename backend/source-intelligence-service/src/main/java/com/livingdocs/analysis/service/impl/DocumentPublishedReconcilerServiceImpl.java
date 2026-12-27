package com.livingdocs.analysis.service.impl;

import com.livingdocs.analysis.adapter.DocumentSourceVerifier;
import com.livingdocs.analysis.dto.response.S03ReadModels.EvidenceLocationView;
import com.livingdocs.analysis.entity.DriftEvidenceEntity;
import com.livingdocs.analysis.entity.DriftIssueEntity;
import com.livingdocs.analysis.kafka.DocumentPublishedEventDecoder.Event;
import com.livingdocs.analysis.kafka.DocumentPublishedEventDecoder.Rejected;
import com.livingdocs.analysis.model.C2Models.DependencyFailure;
import com.livingdocs.analysis.model.C2Models.Outcome;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.Scope;
import com.livingdocs.analysis.client.C2SnapshotClient.WorkflowFailure;
import com.livingdocs.analysis.port.SemanticAssessmentPort;
import com.livingdocs.analysis.port.SourceAuthorityPort.ValidationReceipt;
import com.livingdocs.analysis.repository.AnalysisFindingRepository;
import com.livingdocs.analysis.repository.ControlledDraftWorkRepository;
import com.livingdocs.analysis.repository.DocumentEventInboxStore;
import com.livingdocs.analysis.repository.DocumentEventInboxStore.Decision;
import com.livingdocs.analysis.repository.DriftEvidenceRepository;
import com.livingdocs.analysis.repository.DriftIssueRepository;
import com.livingdocs.analysis.security.S03TenantContext;
import com.livingdocs.analysis.service.DocumentPublishedReconcilerService;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class DocumentPublishedReconcilerServiceImpl implements DocumentPublishedReconcilerService {
	private final S03TenantContext tenants;
	private final DocumentEventInboxStore inbox;
	private final DocumentSourceVerifier verifier;
	private final DriftIssueRepository issues;
	private final DriftEvidenceRepository evidence;
	private final AnalysisFindingRepository findings;
	private final EvidenceLocationExtractor locations;
	private final ControlledDraftWorkRepository controlled;
	private final ObjectProvider<SemanticAssessmentPort.Durable> authority;

	@Override
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	public String reconcile(Event event, String hash) {
		if (!"DOCUMENT_PUBLISHED".equals(event.eventType())) throw new Rejected("SCHEMA");
		Decision initial = tenants.readInTenant(event.tenantId(), () -> inbox.inspect(event, hash));
		if (initial == Decision.DUPLICATE) return initial.name();
		if (initial == Decision.OUT_OF_ORDER || event.sourceLinks().isEmpty()) {
			return record(event, hash, null, "NO_MATCH", null);
		}

		ValidationReceipt receipt;
		try {
			receipt = verifier.verify(event.tenantId(), event.workspaceId(), event.repositoryConnectionId(),
					event.targetKind(), event.targetRef(), event.boundSourceSha());
		} catch (DependencyFailure failure) {
			if (failure.getOutcome() == Outcome.UNAVAILABLE) throw failure;
			return record(event, hash, null, failure.getOutcome().name(), null);
		}
		return record(event, hash, receipt, "NO_MATCH", verifyCorrection(event));
	}

	private UUID verifyCorrection(Event event) {
		var scope = new Scope(event.tenantId(), event.workspaceId(), event.repositoryConnectionId());
		var candidate = tenants.readInTenant(event.tenantId(),
				() -> controlled.behavioralReceipt(scope, event.documentVersionId())).orElse(null);
		if (candidate == null || !event.boundSourceSha().equals(candidate.headSha())) return null;
		var verifier = authority.getIfAvailable();
		if (verifier == null) throw new DependencyFailure(Outcome.UNAVAILABLE);
		try {
			var response = verifier.publicationReceipt(scope, candidate.operation());
			var proof = response.path("correctivePublication");
			if (!candidate.operation().toString().equals(response.path("operationId").asString())
					|| !event.documentId().toString().equals(proof.path("documentId").asString())
					|| !event.documentVersionId().toString().equals(proof.path("documentVersionId").asString())
					|| !event.boundSourceSha().equals(proof.path("headSha").asString())
					|| !proof.path("sectionHash").asString().matches("[0-9a-f]{64}")) return null;
			if (!matchesProof(candidate, proof) || event.sourceLinks().stream().noneMatch(link ->
					link.symbol() == null && link.sourcePath().equals(candidate.claims().get(0).path("sourcePath").asString()))) {
				return null;
			}
			return candidate.driftId();
		} catch (WorkflowFailure failure) {
			if (failure.status() == 429 || failure.status() >= 500) throw new DependencyFailure(Outcome.UNAVAILABLE);
			return null;
		}
	}

	static boolean matchesProof(ControlledDraftWorkRepository.BehavioralReceipt receipt,
			tools.jackson.databind.JsonNode proof) {
		var claims = receipt.claims();
		var ids = proof.path("evidenceIds");
		if (receipt.section() == null || !claims.isArray() || claims.isEmpty()
				|| !ids.isArray() || ids.size() != claims.size()) return false;
		var expected = new java.util.HashSet<String>();
		for (var claim : claims) {
			String id = claim.path("evidenceId").asString("");
			if (id.isBlank() || !expected.add(id)) return false;
		}
		for (var id : ids) if (!id.isString() || !expected.remove(id.asString())) return false;
		try {
			var digest = java.security.MessageDigest.getInstance("SHA-256");
			var hash = digest.digest(receipt.section().getBytes(java.nio.charset.StandardCharsets.UTF_8));
			return java.util.HexFormat.of().formatHex(hash).equals(proof.path("sectionHash").asString(""));
		} catch (java.security.NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
	}

	private String record(Event event, String hash, ValidationReceipt receipt, String fallback, UUID correctedDrift) {
		return tenants.writeInTenant(event.tenantId(), () -> {
			inbox.lockDocument(event);
			Decision decision = inbox.inspect(event, hash);
			if (decision == Decision.DUPLICATE) return decision.name();
			List<DriftIssueEntity> covered = List.of();
			if (decision == Decision.NEW && receipt != null) {
				var open = issues.lockOpenForDocument(event.tenantId(), event.workspaceId(),
						event.repositoryConnectionId(), event.documentId(), event.targetKind().name(), event.targetRef());
				var symbols = verifiedSymbols(event.tenantId(), open);
				covered = open.stream().filter(issue -> issue.getCanonicalSubjectKey().startsWith("BEHAVIOR:")
						? issue.getDriftIssueId().equals(correctedDrift)
							&& event.boundSourceSha().equals(issue.getLastObservedSha())
							&& !issue.getLastObservedAt().isAfter(event.publicationTime())
						: coveredByPublication(issue, event, symbols.get(issue.getDriftIssueId()))).toList();
			}
			Instant now = Instant.now();
			if (!covered.isEmpty() && !receipt.expiresAt().isAfter(now)) throw new DependencyFailure(Outcome.UNAVAILABLE);
			String outcome = decision == Decision.OUT_OF_ORDER ? decision.name() : covered.isEmpty() ? fallback : "PASS";
			if (!inbox.insert(event, hash, outcome)) {
				// A conflicting event with the same identity may have raced on another document.
				return inbox.inspect(event, hash).name();
			}
			for (var issue : covered) {
				issue.resolveByDocumentPublished(event.boundSourceSha(), now);
				evidence.save(DriftEvidenceEntity.resolved(issue, event.eventId(), event.documentVersionId(),
						event.boundSourceSha(), hash, now));
			}
			return outcome;
		});
	}

	private Map<UUID, EvidenceLocationView> verifiedSymbols(UUID tenant, List<DriftIssueEntity> open) {
		var ids = open.stream().filter(i -> !i.getCanonicalSubjectKey().startsWith("FILE:"))
				.map(DriftIssueEntity::getDriftIssueId).toList();
		if (ids.isEmpty()) return Map.of();
		var result = new HashMap<UUID, EvidenceLocationView>();
		for (var finding : findings.latestMismatchFindings(tenant, ids)) {
			if ("VERIFIED".equals(finding.getEvidenceStatus())) {
				var location = locations.extract(finding.getEvidencePayload());
				if (location != null) result.put(finding.getDriftIssueId(), location);
			}
		}
		return result;
	}

	private static boolean coveredByPublication(DriftIssueEntity issue, Event event, EvidenceLocationView location) {
		if (issue.getLastObservedAt().isAfter(event.publicationTime())) return false;
		String subject = issue.getCanonicalSubjectKey();
		// File links may receive new IDs across versions. Never infer symbol coverage from a file name alone.
		if (subject.startsWith("FILE:")) {
			return event.sourceLinks().stream().anyMatch(link -> link.symbol() == null
					&& subject.equals("FILE:" + link.sourcePath()));
		}
		if (subject.startsWith("FILE_SET:") || location == null || !subject.equals(location.symbol())) return false;
		return event.sourceLinks().stream().anyMatch(link -> location.sourcePath().equals(link.sourcePath())
				&& (subject.equals(link.symbol()) || (issue.getBindingId().equals(link.sourceLinkId().toString())
				&& issue.getClaimId().equals("link:" + link.sourceLinkId()))));
	}

	@Override
	@Transactional(timeout = 10)
	public void quarantine(String topic, int partition, long offset, String hash, String code) {
		inbox.quarantine(topic, partition, offset, hash, code);
	}
}
