package com.livingdocs.analysis.service;

import com.livingdocs.analysis.model.C2Models.Assessment;
import com.livingdocs.analysis.model.C2Models.Target;

/** Read-only C2 assessment. The durable AnalysisJob owner must still commit under its local target fence. */
public interface SourceMappingService {
    Assessment inspect(Target target);
    Assessment revalidate(Assessment assessment);
}
