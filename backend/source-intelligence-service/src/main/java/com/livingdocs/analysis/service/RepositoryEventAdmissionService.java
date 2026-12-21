package com.livingdocs.analysis.service;

import com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.Coordinates;
import com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.Event;
import java.util.UUID;

public interface RepositoryEventAdmissionService {
    record Admission(UUID jobId, boolean duplicate) {}

    Admission admit(Event event);
    void quarantine(Coordinates coordinates, String payloadHash, String reason, UUID correlationId);
}
