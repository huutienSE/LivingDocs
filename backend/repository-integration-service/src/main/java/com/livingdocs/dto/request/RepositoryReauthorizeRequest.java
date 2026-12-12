package com.livingdocs.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnore;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Getter;
import lombok.Setter;

/** Explicit authorization-context and provider-selection request for API-051 repository reauthorization. */
@Getter
@Setter
public class RepositoryReauthorizeRequest {

    private static final String POSITIVE_DECIMAL_ID = "^[1-9][0-9]{0,18}$";

    @NotNull
    @Pattern(regexp = GitHubAuthorizationQuery.UUID_PATTERN)
    @Schema(format = "uuid")
    private String authorizationContextId;

    @NotNull
    @Pattern(regexp = POSITIVE_DECIMAL_ID)
    private String installationId;

    @NotNull
    @Min(1)
    private Integer installationPage;

    @NotNull
    @Pattern(regexp = POSITIVE_DECIMAL_ID)
    private String githubRepositoryId;

    @NotNull
    @Min(1)
    private Integer repositoryPage;

    @JsonIgnore
    @Schema(hidden = true)
    @AssertTrue(message = "installationId must be a positive 64-bit integer")
    public boolean isInstallationIdInRange() {
        return isPositiveLong(installationId);
    }

    @JsonIgnore
    @Schema(hidden = true)
    @AssertTrue(message = "githubRepositoryId must be a positive 64-bit integer")
    public boolean isGithubRepositoryIdInRange() {
        return isPositiveLong(githubRepositoryId);
    }

    private static boolean isPositiveLong(String value) {
        if (value == null || !value.matches(POSITIVE_DECIMAL_ID)) {
            return true;
        }
        try {
            return Long.parseLong(value) > 0;
        } catch (NumberFormatException ex) {
            return false;
        }
    }
}
