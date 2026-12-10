package com.livingdocs.identity.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
@Schema(requiredProperties = {"items", "page", "size", "totalElements"})
public class PlatformProvisioningRequestPage {
    private final List<Item> items;
    @Schema(minimum = "0")
    private final int page;
    @Schema(minimum = "1", maximum = "100")
    private final int size;
    @Schema(minimum = "0")
    private final long totalElements;

    public enum Status { PENDING, APPROVED, REJECTED, PROVISIONED, INVALIDATED }

    @Getter
    @RequiredArgsConstructor
    @Schema(name = "PlatformProvisioningQueueItem",
            requiredProperties = {"requestId", "requesterIdentityId", "organizationName", "purpose",
                    "status", "createdAt", "version"})
    public static class Item {
        private final UUID requestId;
        private final UUID requesterIdentityId;
        private final String organizationName;
        @Schema(nullable = true)
        private final String purpose;
        private final Status status;
        private final Instant createdAt;
        @Schema(minimum = "0")
        private final long version;
    }
}
