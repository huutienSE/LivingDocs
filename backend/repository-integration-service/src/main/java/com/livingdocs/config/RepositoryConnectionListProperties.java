package com.livingdocs.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Server-enforced pagination bounds, timeouts, and permission mapping for API-048 (D01, D04, D06). */
@Getter
@Setter
@Validated
@ConfigurationProperties("livingdocs.repository.connection.list")
public class RepositoryConnectionListProperties {
    @Min(1)
    private int defaultPageSize = 20;

    @Min(1)
    private int maxPageSize = 100;

    @NotNull
    private Duration requestTimeout = Duration.ofSeconds(5);

    @NotNull
    private Duration s01ConnectTimeout = Duration.ofMillis(500);

    @NotNull
    private Duration s01CallTimeout = Duration.ofMillis(1500);

    @NotNull
    private Duration s01SnapshotMaxAge = Duration.ofSeconds(5);

    @NotNull
    private Duration dbQueryBudget = Duration.ofMillis(2500);

    @NotBlank
    private String readPermission = "WORKSPACE_VIEW";

    @NotBlank
    private String adminTenantPermission = "TENANT_ADMIN";

    private String adminWorkspacePermission = "";

    @AssertTrue(message = "defaultPageSize must be less than or equal to maxPageSize")
    public boolean isDefaultPageSizeWithinMax() {
        return defaultPageSize <= maxPageSize;
    }

    @AssertTrue(message = "timeout and budget durations must be positive")
    public boolean areDurationsPositive() {
        return isPositive(requestTimeout)
                && isPositive(s01ConnectTimeout)
                && isPositive(s01CallTimeout)
                && isPositive(s01SnapshotMaxAge)
                && isPositive(dbQueryBudget);
    }

    private static boolean isPositive(Duration value) {
        return value != null && !value.isZero() && !value.isNegative();
    }
}
