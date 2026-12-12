package com.livingdocs.analysis.service;

import com.livingdocs.analysis.dto.request.RevalidationImpactRequest;
import com.livingdocs.analysis.dto.response.RevalidationImpactResponse;

public interface RevalidationImpactService {
	RevalidationImpactResponse evaluate(RevalidationImpactRequest request);
}
