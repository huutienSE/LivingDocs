package com.livingdocs.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Resource bounds for exact source evidence; byte limits reserve one sentinel byte for truncation detection. */
@Getter @Setter @Validated
@ConfigurationProperties("livingdocs.source.content")
public class SourceContentProperties {
    @Min(1) private int maxBlobBytes = 65536;
    @Min(1) private int maxTreeEntries = 100000;
    @Min(1) @Max(Integer.MAX_VALUE - 1) private int maxTreeResponseBytes = 7000000;
    @Min(1) @Max(Integer.MAX_VALUE - 1) private int maxPrMetadataResponseBytes = 7000000;
}
