package com.livingdocs.analysis.dto.response;

import com.livingdocs.analysis.evidence.SourceEvidenceMapper.EvidenceStatus;
import com.livingdocs.analysis.impact.ImpactClassifier.ImpactOutcome;
import java.util.List;

public record RevalidationImpactResponse(
		Outcome outcome, String evaluatedHeadSha, EvidenceStatus evidenceStatus,
		String reasonCode, List<RevalidationEvidenceRef> evidenceRefs) {

	public enum Outcome { NO_RELEVANT_IMPACT, RELEVANT_IMPACT, INCONCLUSIVE }

	public record RevalidationEvidenceRef(
			String sourcePath, String symbol, ImpactOutcome impactOutcome, String driftClassification) {}
}
