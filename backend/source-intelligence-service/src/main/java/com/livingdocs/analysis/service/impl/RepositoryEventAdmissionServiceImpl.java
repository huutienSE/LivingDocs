package com.livingdocs.analysis.service.impl;

import com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.Coordinates;
import com.livingdocs.analysis.kafka.C1RepositoryEventDecoder.Event;
import com.livingdocs.analysis.repository.RepositoryEventInboxStore;
import com.livingdocs.analysis.security.S03TenantContext;
import com.livingdocs.analysis.service.RepositoryEventAdmissionService;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class RepositoryEventAdmissionServiceImpl implements RepositoryEventAdmissionService {
    private final RepositoryEventInboxStore store;
    private final S03TenantContext tenants;

    @Override
    public Admission admit(Event event) {
        return tenants.writeInTenant(event.tenantId(), () -> store.admit(event));
    }

    @Override
    @Transactional(timeout = 10)
    public void quarantine(Coordinates coordinates, String hash, String reason, UUID correlationId) {
        store.quarantine(coordinates, hash, reason, correlationId);
    }
}
