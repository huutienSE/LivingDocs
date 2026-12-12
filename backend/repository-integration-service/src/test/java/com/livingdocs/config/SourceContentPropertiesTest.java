package com.livingdocs.config;

import com.livingdocs.client.GitHubInstallationTokenProvider;
import com.livingdocs.client.GitHubSourceClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class SourceContentPropertiesTest {
    private final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(GitHubSourceClient.class)
            .withBean(GitHubInstallationTokenProvider.class, () -> mock(GitHubInstallationTokenProvider.class))
            .withBean(ObjectMapper.class, () -> JsonMapper.builder().build());

    @Test void configuredLimitsAreBoundAtTheApplicationBoundary() {
        context.withPropertyValues("livingdocs.source.content.max-blob-bytes=123",
                "livingdocs.source.content.max-tree-entries=456",
                "livingdocs.source.content.max-tree-response-bytes=1024",
                "livingdocs.source.content.max-pr-metadata-response-bytes=400000").run(application -> {
            assertThat(application).hasNotFailed();
            var limits = application.getBean(SourceContentProperties.class);
            assertThat(limits.getMaxBlobBytes()).isEqualTo(123);
            assertThat(limits.getMaxTreeEntries()).isEqualTo(456);
            assertThat(limits.getMaxTreeResponseBytes()).isEqualTo(1024);
            assertThat(limits.getMaxPrMetadataResponseBytes()).isEqualTo(400000);
        });
    }

    @ParameterizedTest
    @CsvSource({"max-blob-bytes,0", "max-tree-entries,0", "max-tree-response-bytes,0",
            "max-pr-metadata-response-bytes,0", "max-tree-response-bytes,2147483647",
            "max-pr-metadata-response-bytes,2147483647"})
    void invalidOrOverflowingLimitsPreventStartup(String name, String value) {
        context.withPropertyValues("livingdocs.source.content." + name + "=" + value)
                .run(application -> assertThat(application).hasFailed());
    }
}
