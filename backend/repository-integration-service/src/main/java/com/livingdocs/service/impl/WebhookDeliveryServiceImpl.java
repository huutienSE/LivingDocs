package com.livingdocs.service.impl;

import com.livingdocs.dto.response.WebhookDeliveryResponse;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.exception.SourceApiException;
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
            throw mapFailure(ex.getCause() != null ? ex.getCause() : ex);
        } catch (RuntimeException ex) {
            throw mapFailure(ex);
        }
    }

    private static RepositoryConnectionException mapFailure(Throwable failure) {
        if (failure instanceof RepositoryConnectionException rce) {
            return rce;
        }
        if (failure instanceof JacksonException) {
            return new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST, failure);
        }
        if (failure instanceof IllegalArgumentException iae) {
            String msg = iae.getMessage() == null ? "" : iae.getMessage();
            if (msg.contains("Invalid webhook signature")) {
                return new RepositoryConnectionException(RepositoryConnectionError.WEBHOOK_SIGNATURE_INVALID, iae);
            }
            if (msg.contains("exceeds configured limit") || msg.contains("Too many webhook headers")
                    || msg.contains("too large")) {
                return new RepositoryConnectionException(RepositoryConnectionError.PAYLOAD_TOO_LARGE, iae);
            }
            return new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST, iae);
        }
        if (failure instanceof SourceApiException || failure instanceof DataAccessException
                || failure instanceof IllegalStateException) {
            String msg = failure.getMessage() == null ? "" : failure.getMessage();
            if (msg.contains("deadline") || msg.contains("timed out") || msg.contains("Deadline")) {
                return new RepositoryConnectionException(RepositoryConnectionError.WEBHOOK_DEADLINE_EXCEEDED, failure);
            }
            return new RepositoryConnectionException(RepositoryConnectionError.WEBHOOK_ADMISSION_UNAVAILABLE, failure);
        }
        return new RepositoryConnectionException(RepositoryConnectionError.WEBHOOK_ADMISSION_UNAVAILABLE, failure);
    }
}
