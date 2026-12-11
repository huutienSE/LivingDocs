package com.livingdocs.service.impl;

import com.livingdocs.dto.response.WebhookDeliveryResponse;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.exception.SourceApiException;
import com.livingdocs.exception.SourceApiException.UnavailableReason;
import com.livingdocs.exception.WebhookIngressException;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.service.WebhookAdmissionService;
import com.livingdocs.service.WebhookAdmissionService.AdmissionResult;
import com.livingdocs.service.WebhookDeliveryService;
import com.livingdocs.service.WebhookIngressService;
import com.livingdocs.webhook.PreparedWebhook;
import com.livingdocs.webhook.WebhookSecretProvider;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;

/**
 * Orchestrates API-068 webhook delivery: secret lookup, raw-body HMAC + GitHub verification,
 * and atomic durable admission before returning 202.
 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class WebhookDeliveryServiceImpl implements WebhookDeliveryService {
    private static final Logger LOG = LoggerFactory.getLogger(WebhookDeliveryServiceImpl.class);

    private final WebhookSecretProvider secrets;
    private final WebhookIngressService ingress;
    private final WebhookAdmissionService admission;

    @Override
    public WebhookDeliveryResponse handle(InputStream body, Map<String, List<String>> headers, UUID correlationId) {
        Objects.requireNonNull(body, "body required");
        Objects.requireNonNull(correlationId, "correlationId required");

        try {
            PreparedWebhook prepared = secrets.withSecret(secret -> ingress.prepare(body, headers, secret));
            AdmissionResult result = admission.admit(prepared, correlationId);
            return new WebhookDeliveryResponse(
                    prepared.deliveryId(),
                    result.outcome().name(),
                    result.acceptedCount());
        } catch (RepositoryConnectionException ex) {
            throw ex;
        } catch (CompletionException ex) {
            throw mapFailure(ex.getCause() != null ? ex.getCause() : ex, correlationId);
        } catch (RuntimeException ex) {
            throw mapFailure(ex, correlationId);
        }
    }

    private static RepositoryConnectionException mapFailure(Throwable failure, UUID correlationId) {
        if (failure instanceof RepositoryConnectionException rce) {
            return rce;
        }
        if (failure instanceof WebhookIngressException wie) {
            return new RepositoryConnectionException(wie.getError());
        }
        if (failure instanceof JacksonException || failure instanceof IllegalArgumentException) {
            return new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        if (failure instanceof SourceApiException sae) {
            UnavailableReason reason = sae.getUnavailableReason();
            if (reason == UnavailableReason.REQUEST_DEADLINE_EXCEEDED
                    || reason == UnavailableReason.REQUEST_BUDGET_UNAVAILABLE) {
                return new RepositoryConnectionException(RepositoryConnectionError.WEBHOOK_DEADLINE_EXCEEDED);
            }
            return new RepositoryConnectionException(RepositoryConnectionError.WEBHOOK_ADMISSION_UNAVAILABLE);
        }
        if (failure instanceof DataAccessException || failure instanceof IllegalStateException) {
            return new RepositoryConnectionException(RepositoryConnectionError.WEBHOOK_ADMISSION_UNAVAILABLE);
        }
        LOG.error("Unexpected error handling webhook delivery (correlationId={})", correlationId, failure);
        return new RepositoryConnectionException(RepositoryConnectionError.INTERNAL_ERROR);
    }
}
