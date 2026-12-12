package com.livingdocs.analysis.config;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter @Setter @ConfigurationProperties("livingdocs.c2")
public class C2Properties {
    private boolean enabled;
    private URI identityBaseUrl;
    private URI repositoryBaseUrl;
    private URI documentBaseUrl;
    private Path secretPath;
    private boolean allowInsecureLoopback;
    private boolean allowInsecureHttp;
    private Duration timeout = Duration.ofSeconds(10);
    private int maxPages = 10000;
}
