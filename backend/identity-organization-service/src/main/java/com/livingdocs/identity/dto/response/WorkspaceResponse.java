package com.livingdocs.identity.dto.response;

import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public class WorkspaceResponse {
    private final UUID workspaceId;
    private final UUID tenantId;
    private final String name;
    private final String status;
    private final Instant createdAt;
}
