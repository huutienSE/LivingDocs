package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.dto.request.PlatformTenantProvisionRequest;
import com.livingdocs.identity.exception.AuthorityException;
import com.livingdocs.identity.model.AuthorityCommands.CreateTenantWithInitialOwner;
import com.livingdocs.identity.repository.PlatformTenantProvisioningRepository;
import com.livingdocs.identity.security.TenantContext;
import com.livingdocs.identity.service.PlatformTenantProvisioningService;
import com.livingdocs.identity.service.TenantProvisioningOperations;
import java.sql.SQLException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PlatformTenantProvisioningServiceImpl implements PlatformTenantProvisioningService {
    private final TenantContext context;
    private final PlatformTenantProvisioningRepository requests;
    private final TenantProvisioningOperations tenants;

    @Override
    public Execution provision(UUID actor, UUID key, PlatformTenantProvisionRequest request, String correlationId) {
        try {
            return context.writeForIdentity(actor, () -> {
                var execution = requests.prepare(request.getApprovedProvisionRequestId(), key,
                        request.getExpectedVersion(), correlationId);
                if (execution.outcome() != Outcome.PREPARED) return execution;

                requests.selectWriter();
                UUID membershipId = tenants.create(new CreateTenantWithInitialOwner(
                        execution.tenantId(), execution.tenantName(), execution.ownerIdentityId()));
                requests.restoreRuntimeRole();
                return requests.finish(execution.requestId(), membershipId);
            });
        } catch (DataAccessException ex) {
            throw translate(ex);
        }
    }

    private static RuntimeException translate(DataAccessException ex) {
        if (!(ex.getMostSpecificCause() instanceof SQLException sql) || sql.getSQLState() == null) return ex;
        return switch (sql.getSQLState()) {
            case "P1921" -> new AuthorityException("PLATFORM_TENANT_PROVISION_PERMISSION_REQUIRED");
            case "P1922" -> new ProvisioningFailure(Reason.NOT_FOUND);
            case "P1923" -> new ProvisioningFailure(Reason.KEY_CONFLICT);
            case "P1924" -> new ProvisioningFailure(Reason.NOT_APPROVED);
            case "P1925" -> new ProvisioningFailure(Reason.VERSION_CONFLICT);
            case "P1926" -> new ProvisioningFailure(Reason.ALREADY_PROVISIONED);
            case "P1927" -> new ProvisioningFailure(Reason.APPROVAL_UNVERIFIED);
            case "P1928" -> new ProvisioningFailure(Reason.INVALIDATED);
            default -> ex;
        };
    }
}
