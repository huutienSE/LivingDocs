package com.livingdocs.analysis.service.impl;

import com.livingdocs.analysis.adapter.DocumentSourceVerifier;
import com.livingdocs.analysis.dto.response.S03ReadModels.EvidenceLocationView;
import com.livingdocs.analysis.entity.DriftEvidenceEntity;
import com.livingdocs.analysis.entity.DriftIssueEntity;
import com.livingdocs.analysis.kafka.DocumentPublishedEventDecoder.Event;
import com.livingdocs.analysis.kafka.DocumentPublishedEventDecoder.Rejected;
import com.livingdocs.analysis.model.C2Models.DependencyFailure;
import com.livingdocs.analysis.model.C2Models.Outcome;
import com.livingdocs.analysis.port.SourceAuthorityPort.ValidationReceipt;
import com.livingdocs.analysis.repository.AnalysisFindingRepository;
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

	@Override
	@Transactional(propagation = Propagation.NOT_SUPPORTED)
	public String reconcile(Event event, String hash) {
		if (!"DOCUMENT_PUBLISHED".equals(event.eventType())) throw new Rejected("SCHEMA");
		Decision initial = tenants.readInTenant(event.tenantId(), () -> inbox.inspect(event, hash));
		if (initial == Decision.DUPLICATE) return initial.name();
		if (initial == Decision.OUT_OF_ORDER || event.sourceLinks().isEmpty()) {
			return record(event, hash, null, "NO_MATCH");
		}

		ValidationReceipt receipt;
		try {
			receipt = verifier.verify(event.tenantId(), event.workspaceId(), event.repositoryConnectionId(),
					event.targetKind(), event.targetRef(), event.boundSourceSha());
		} catch (DependencyFailure failure) {
			if (failure.getOutcome() == Outcome.UNAVAILABLE) throw failure;
			return record(event, hash, null, failure.getOutcome().name());
		}
		return record(event, hash, receipt, "NO_MATCH");
	}

	private String record(Event event, String hash, ValidationReceipt receipt, String fallback) {
		return tenants.writeInTenant(event.tenantId(), () -> {
			inbox.lockDocument(event);
			Decision decision = inbox.inspect(event, hash);
			if (decision == Decision.DUPLICATE) return decision.name();
			List<DriftIssueEntity> covered = List.of();
			if (decision == Decision.NEW && receipt != null) {
				var open = issues.lockOpenForDocument(event.tenantId(), event.workspaceId(),
						event.repositoryConnectionId(), event.documentId(), event.targetKind().name(), event.targetRef());
				var symbols = verifiedSymbols(event.tenantId(), open);
				covered = open.stream().filter(issue -> coveredByPublication(issue, event,
						symbols.get(issue.getDriftIssueId()))).toList();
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
