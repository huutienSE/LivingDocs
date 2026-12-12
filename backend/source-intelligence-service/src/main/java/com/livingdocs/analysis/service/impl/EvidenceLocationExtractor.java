package com.livingdocs.analysis.service.impl;

import com.livingdocs.analysis.ast.JavaParseResult.SourceRange;
import com.livingdocs.analysis.dto.response.S03ReadModels.EvidenceLocationView;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.FindingEvidenceJsonPayload;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.SourceLocatorJsonPayload;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.WitnessJsonPayload;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Extracts sanitized {@link EvidenceLocationView} coordinates from persisted {@code evidence_payload} JSONB.
 * Never returns raw source code.
 */
@Component
public class EvidenceLocationExtractor {

	private final JsonMapper jsonMapper;

	public EvidenceLocationExtractor(JsonMapper jsonMapper) {
		this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
	}

	public EvidenceLocationView extract(String evidencePayloadJson) {
		if (evidencePayloadJson == null || evidencePayloadJson.isBlank()) {
			return null;
		}
		FindingEvidenceJsonPayload payload;
		try {
			payload = jsonMapper.readValue(evidencePayloadJson, FindingEvidenceJsonPayload.class);
		} catch (RuntimeException ignored) {
			return null;
		}
		if (payload == null || payload.witnesses() == null || payload.witnesses().isEmpty()) {
			return null;
		}

		SourceLocatorJsonPayload selected = selectPrimaryLocator(payload.witnesses());
		if (selected == null || selected.path() == null || selected.path().isBlank()) {
			return null;
		}
		Integer startLine = null;
		Integer endLine = null;
		if (selected.ranges() != null && !selected.ranges().isEmpty()) {
			SourceRange first = selected.ranges().getFirst();
			if (first.startLine() >= 1) {
				startLine = first.startLine();
				endLine = first.endLine() >= first.startLine() ? first.endLine() : first.startLine();
			}
		}
		String symbol = selected.symbolKey() != null && !selected.symbolKey().isBlank()
				? selected.symbolKey()
				: null;
		return new EvidenceLocationView(selected.path(), symbol, startLine, endLine);
	}

	private static SourceLocatorJsonPayload selectPrimaryLocator(List<WitnessJsonPayload> witnesses) {
		// Prefer AFTER or TARGET locators from VERIFIED witnesses; fall back cleanly to any valid locator.
		SourceLocatorJsonPayload fallback = null;
		for (WitnessJsonPayload witness : witnesses) {
			if (!"VERIFIED".equals(witness.status()) || witness.sourceLocators() == null) {
				continue;
			}
			for (SourceLocatorJsonPayload locator : witness.sourceLocators()) {
				if (locator.path() == null || locator.path().isBlank()) {
					continue;
				}
				if ("AFTER".equals(locator.sideRole()) || "TARGET".equals(locator.sideRole())) {
					return locator;
				}
				if (fallback == null) {
					fallback = locator;
				}
			}
		}
		if (fallback != null) {
			return fallback;
		}
		for (WitnessJsonPayload witness : witnesses) {
			if (witness.sourceLocators() == null) {
				continue;
			}
			for (SourceLocatorJsonPayload locator : witness.sourceLocators()) {
				if (locator.path() != null && !locator.path().isBlank()) {
					if ("AFTER".equals(locator.sideRole()) || "TARGET".equals(locator.sideRole())) {
						return locator;
					}
					if (fallback == null) {
						fallback = locator;
					}
				}
			}
		}
		return fallback;
	}
}
