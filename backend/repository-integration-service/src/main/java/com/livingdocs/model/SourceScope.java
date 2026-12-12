package com.livingdocs.model;

import com.livingdocs.exception.SourceApiError;
import com.livingdocs.exception.SourceApiException;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.EqualsAndHashCode;
import lombok.Value;
import lombok.experimental.Accessors;

/** Phạm vi lấy từ quyền truy cập đã xác thực, không lấy từ dữ liệu chưa kiểm chứng. */
@Value
@Accessors(fluent = true)
public class SourceScope {
    private final UUID tenantId;
    private final UUID workspaceId;
    @EqualsAndHashCode.Exclude
    private final Instant serviceTokenExpiresAt;
    @EqualsAndHashCode.Exclude
    private final Long bindingRevision;

    public SourceScope(UUID tenantId, UUID workspaceId) {
        this(tenantId, workspaceId, null);
    }

    public SourceScope(UUID tenantId, UUID workspaceId, Instant serviceTokenExpiresAt) {
        this(tenantId, workspaceId, serviceTokenExpiresAt, null);
    }

    public SourceScope(UUID tenantId, UUID workspaceId, Instant serviceTokenExpiresAt, Long bindingRevision) {
        this.tenantId = Objects.requireNonNull(tenantId);
        this.workspaceId = Objects.requireNonNull(workspaceId);
        this.serviceTokenExpiresAt = serviceTokenExpiresAt;
        this.bindingRevision = bindingRevision;
    }

    public void requireActiveIdentity(Clock clock) {
        requireActiveIdentity(serviceTokenExpiresAt, clock);
    }

    public void requireBinding(long currentRevision) {
        if (bindingRevision != null && (bindingRevision < 1 || currentRevision < 1 || bindingRevision != currentRevision))
            throw new SourceApiException(SourceApiError.FORBIDDEN_SCOPE);
    }

    public static void requireActiveIdentity(Instant expiresAt, Clock clock) {
        if (expiresAt != null && !clock.instant().isBefore(expiresAt)) {
            throw new SourceApiException(SourceApiError.INVALID_SERVICE_IDENTITY);
        }
    }
}
