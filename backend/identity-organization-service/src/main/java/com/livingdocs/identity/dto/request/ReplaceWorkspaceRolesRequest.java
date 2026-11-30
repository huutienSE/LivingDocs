package com.livingdocs.identity.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class ReplaceWorkspaceRolesRequest {
    @NotNull
    private List<@NotBlank String> roleCodes;
}
