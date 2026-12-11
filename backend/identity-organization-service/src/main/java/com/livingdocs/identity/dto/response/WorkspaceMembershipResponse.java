package com.livingdocs.identity.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.UUID;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public class WorkspaceMembershipResponse {
    private final UUID workspaceMembershipId;
    private final UUID tenantId;
    private final UUID workspaceId;
    private final UUID tenantMembershipId;
    private final UUID identityId;
    @Schema(format = "email") private final String email;
    private final String status;
    private final List<String> roleCodes;
    private final long roleSetVersion;
}
