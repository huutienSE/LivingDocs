package com.livingdocs.identity.dto.request;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class AddWorkspaceMemberRequest {
    @NotNull
    private UUID tenantMembershipId;
}
