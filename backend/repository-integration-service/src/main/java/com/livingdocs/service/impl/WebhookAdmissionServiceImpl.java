package com.livingdocs.service.impl;

import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.SourceRequestDeadline;
import com.livingdocs.repository.WebhookAdmissionStore;
import com.livingdocs.service.WebhookAdmissionService;
import com.livingdocs.webhook.PreparedWebhook;
import com.livingdocs.webhook.WebhookFoundation.Proposal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Orchestrates per-tenant atomic webhook admission under the caller's remaining
 * request deadline without holding DB locks across GitHub network calls.
 */
@Service
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class WebhookAdmissionServiceImpl implements WebhookAdmissionService {
    private final WebhookAdmissionStore store;
    private final TransactionTemplate txTemplate;
    private final SourceRequestExecutor requests;

    public WebhookAdmissionServiceImpl(
            WebhookAdmissionStore store,
            PlatformTransactionManager transactionManager,
            SourceRequestExecutor requests) {
        this.store = Objects.requireNonNull(store, "store required");
        this.txTemplate = new TransactionTemplate(Objects.requireNonNull(transactionManager, "transactionManager required"));
        this.requests = Objects.requireNonNull(requests, "requests required");
    }

    @Override
    public AdmissionResult admit(PreparedWebhook prepared, UUID correlationId) {
        Objects.requireNonNull(prepared, "prepared required");
        Objects.requireNonNull(correlationId, "correlationId required");

        if (prepared.proposals().isEmpty()) {
            return new AdmissionResult(Outcome.IGNORED, 0);
        }

        if (prepared.deliveryId() == null || prepared.deliveryId().isBlank()) {
            throw new IllegalArgumentException("PreparedWebhook deliveryId is required for admission");
        }

        Map<UUID, List<Proposal>> byTenant = new TreeMap<>();
        for (Proposal proposal : prepared.proposals()) {
            if (proposal.expiresAt() == null || !Instant.now().isBefore(proposal.expiresAt())) {
                throw new RepositoryConnectionException(RepositoryConnectionError.WEBHOOK_DEADLINE_EXCEEDED);
            }
            byTenant.computeIfAbsent(proposal.binding().tenant(), ignored -> new java.util.ArrayList<>())
                    .add(proposal);
        }

        return requests.execute(prepared.deadline(), () -> admitByTenant(prepared, correlationId, byTenant));
    }

    private AdmissionResult admitByTenant(
            PreparedWebhook prepared,
            UUID correlationId,
            Map<UUID, List<Proposal>> byTenant) {
        int totalAccepted = 0;
        boolean sawDuplicate = false;

        for (var entry : byTenant.entrySet()) {
            SourceRequestDeadline.check();
            UUID tenantId = entry.getKey();
            List<Proposal> tenantProposals = entry.getValue();
            for (Proposal p : tenantProposals) {
                if (p.expiresAt() == null || !Instant.now().isBefore(p.expiresAt())) {
                    throw new RepositoryConnectionException(RepositoryConnectionError.WEBHOOK_DEADLINE_EXCEEDED);
                }
            }
            var tenantResult = txTemplate.execute(status -> store.admitTenant(
                    tenantId,
                    prepared.deliveryId(),
                    prepared.event(),
                    correlationId,
                    tenantProposals));
            if (tenantResult == null) {
                throw new RepositoryConnectionException(RepositoryConnectionError.WEBHOOK_ADMISSION_UNAVAILABLE);
            }
            totalAccepted += tenantResult.acceptedCount();
            sawDuplicate |= tenantResult.sawDuplicate();
        }

        if (totalAccepted > 0) {
            return new AdmissionResult(Outcome.ACCEPTED, totalAccepted);
        }
        if (sawDuplicate) {
            return new AdmissionResult(Outcome.DUPLICATE, 0);
        }
        return new AdmissionResult(Outcome.IGNORED, 0);
    }
}
