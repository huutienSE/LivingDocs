package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.dto.request.PlatformProvisioningDecisionRequest;
import com.livingdocs.identity.dto.response.PlatformProvisioningDecisionView;
import com.livingdocs.identity.dto.response.PlatformProvisioningRequestPage;
import com.livingdocs.identity.exception.AuthorityException;
import com.livingdocs.identity.repository.PlatformProvisioningRequestRepository;
import com.livingdocs.identity.security.TenantContext;
import com.livingdocs.identity.service.PlatformProvisioningRequestService;
import java.sql.SQLException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PlatformProvisioningRequestServiceImpl implements PlatformProvisioningRequestService {
    private final PlatformProvisioningRequestRepository requests;
    private final TenantContext context;

    @Override
    public PlatformProvisioningRequestPage list(UUID actor, PlatformProvisioningRequestPage.Status status,
                                                int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Invalid page");
        try {
            return context.readForIdentity(actor, () -> requests.list(status, page, size));
        } catch (DataAccessException ex) {
            throw translate(ex);
        }
    }

    @Override
    public PlatformProvisioningDecisionView decide(UUID actor, UUID request, UUID key,
                                                   PlatformProvisioningDecisionRequest body, String correlationId) {
        try {
            return context.writeForIdentity(actor, () -> requests.decide(request, key, body, correlationId));
        } catch (DataAccessException ex) {
            throw translate(ex);
        }
    }

    private static RuntimeException translate(DataAccessException ex) {
        if (!(ex.getMostSpecificCause() instanceof SQLException sql) || sql.getSQLState() == null) return ex;
        return switch (sql.getSQLState()) {
            case "P1911" -> new AuthorityException("PLATFORM_PROVISIONING_PERMISSION_REQUIRED");
            case "P1912" -> new DecisionFailure(HttpStatus.NOT_FOUND, "PROVISIONING_REQUEST_NOT_FOUND",
                    "The provisioning request does not exist");
            case "P1913" -> new DecisionFailure(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                    "This key was used with a different decision");
            case "P1914" -> new DecisionFailure(HttpStatus.CONFLICT, "PROVISIONING_REQUEST_ALREADY_DECIDED",
                    "The request has already been decided");
            case "P1915" -> new DecisionFailure(HttpStatus.CONFLICT, "PROVISIONING_REQUEST_VERSION_CONFLICT",
                    "Reload the request before deciding");
            case "P1916" -> new DecisionFailure(HttpStatus.CONFLICT, "PROVISIONING_REQUESTER_INELIGIBLE",
                    "The requester is no longer eligible to provision an organization");
            case "22023" -> new IllegalArgumentException("Invalid request");
            default -> ex;
        };
    }
}
