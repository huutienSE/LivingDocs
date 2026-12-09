package com.livingdocs.config;

import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Bounded deadlines, retry budgets, and S01 workload settings for API-047. */
@Getter
@Setter
@ConfigurationProperties("livingdocs.repository.connection")
public class RepositoryConnectionProperties {
    private String s01ServiceTokenUri = "";
    private String s01EvaluateUri = "";
    private String s01WorkloadSecretPath = "";
    private String s01WorkloadId = "s02";
    private Duration requestTimeout = Duration.ofSeconds(10);
    private Duration s01ConnectTimeout = Duration.ofMillis(500);
    private Duration s01CallTimeout = Duration.ofMillis(2000);
    private Duration githubCallTimeout = Duration.ofMillis(2500);
    private int maxTransientRetries = 1;
    private int dbTransactionTimeoutSeconds = 3;
}
