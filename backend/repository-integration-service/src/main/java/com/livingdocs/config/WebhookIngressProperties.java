package com.livingdocs.config;

import java.time.Duration;
import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** D15 limits; defaults are justified by the measured webhook fixtures. */
@Getter
@ConfigurationProperties("livingdocs.webhook")
public final class WebhookIngressProperties {
    public static final Duration MAX_TIMEOUT=Duration.ofSeconds(8);
    private final int maxBodyBytes;
    private final int maxHeaderCount;
    private final int maxHeaderBytes;
    private final Duration requestTimeout;

    public WebhookIngressProperties(Integer maxBodyBytes,Integer maxHeaderCount,Integer maxHeaderBytes,Duration requestTimeout) {
        this.maxBodyBytes=maxBodyBytes==null ? 256*1024 : maxBodyBytes;
        this.maxHeaderCount=maxHeaderCount==null ? 64 : maxHeaderCount;
        this.maxHeaderBytes=maxHeaderBytes==null ? 16*1024 : maxHeaderBytes;
        this.requestTimeout=requestTimeout==null ? MAX_TIMEOUT : requestTimeout;
        if(this.maxBodyBytes<=0 || this.maxBodyBytes==Integer.MAX_VALUE || this.maxHeaderCount<=0 || this.maxHeaderBytes<=0
                || this.requestTimeout.isZero() || this.requestTimeout.isNegative() || this.requestTimeout.compareTo(MAX_TIMEOUT)>0)
            throw new IllegalArgumentException("Webhook limits must be positive and total timeout must not exceed eight seconds");
    }
}
