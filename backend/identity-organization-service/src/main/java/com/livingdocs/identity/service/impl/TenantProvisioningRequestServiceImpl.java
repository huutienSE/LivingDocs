package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.dto.request.TenantProvisioningRequestCreate;
import com.livingdocs.identity.dto.response.TenantProvisioningRequestPage;
import com.livingdocs.identity.dto.response.TenantProvisioningRequestView;
import com.livingdocs.identity.exception.AuthorityException;
import com.livingdocs.identity.repository.PlatformAuthorityRepository;
import com.livingdocs.identity.repository.TenantProvisioningRequestRepository;
import com.livingdocs.identity.security.TenantContext;
import com.livingdocs.identity.service.TenantProvisioningRequestService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import static com.livingdocs.identity.service.TenantProvisioningRequestService.Conflict.Reason.ACTIVE_TENANT_MEMBERSHIP_EXISTS;
import static com.livingdocs.identity.service.TenantProvisioningRequestService.Conflict.Reason.IDEMPOTENCY_CONFLICT;
import static com.livingdocs.identity.service.TenantProvisioningRequestService.Conflict.Reason.TENANT_PROVISIONING_REQUEST_ALREADY_OPEN;

@Service
@RequiredArgsConstructor
public class TenantProvisioningRequestServiceImpl implements TenantProvisioningRequestService {
    private final TenantProvisioningRequestRepository requests;
    private final TenantContext context;
    private final PlatformAuthorityRepository platformAuthority;

    @Override
    public Submission submit(UUID actor, UUID key, TenantProvisioningRequestCreate body) {
        String organizationName = body.getOrganizationName();
        String purpose = body.getPurpose();
        String digest = digest(organizationName, purpose);
        return context.writeForIdentity(actor, () -> {
            boolean platformAdmin = platformAuthority.lockProvisioningSubmitter();
            var previous = requests.findDigest(actor, key);
            if (previous.isPresent()) return replay(actor, key, digest, previous.get());

            if (platformAdmin) throw new AuthorityException("PLATFORM_ADMIN_PROVISIONING_REQUEST_FORBIDDEN");
            if (requests.hasActiveMembership(actor)) throw new Conflict(ACTIVE_TENANT_MEMBERSHIP_EXISTS);

            if (requests.insertPending(actor, key, digest, organizationName, purpose) == 1) {
                return new Submission(true, requests.findRequest(actor, key).orElseThrow());
            }
            // READ COMMITTED: this statement sees a winner that committed while INSERT waited.
            String winningDigest = requests.findDigest(actor, key)
                    .orElseThrow(() -> new Conflict(TENANT_PROVISIONING_REQUEST_ALREADY_OPEN));
            return replay(actor, key, digest, winningDigest);
        });
    }

    @Override
    public TenantProvisioningRequestPage listOwn(UUID actor, int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Invalid page");
        return context.readForIdentity(actor, () -> {
            long total = requests.countByRequesterIdentityId(actor);
            List<TenantProvisioningRequestView> items = (long) page * size >= total ? List.of()
                    : requests.listOwn(actor, PageRequest.of(page, size));
            return new TenantProvisioningRequestPage(items, page, size, total);
        });
    }

    private Submission replay(UUID actor, UUID key, String digest, String previousDigest) {
        if (!digest.equals(previousDigest)) throw new Conflict(IDEMPOTENCY_CONFLICT);
        return new Submission(false, requests.findRequest(actor, key).orElseThrow());
    }

    private static String digest(String organizationName, String purpose) {
        // NUL is rejected by the DTO and separates the two normalized fields unambiguously.
        String normalized = organizationName + '\0' + (purpose == null ? "" : purpose);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }
}
