package com.livingdocs.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

/** Verifies API-100 durable idempotency receipts survive full application restart and new connection pools. */
class DocumentCreateRestartIntegrationTest extends PostgresTestSupport {
    private ConfigurableApplicationContext startApp() {
        var props = new HashMap<String, Object>(properties());
        props.put("server.port", 0);
        return new SpringApplicationBuilder(DocumentGovernanceServiceApplication.class)
                .run(props.entrySet().stream()
                        .map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
                        .toArray(String[]::new));
    }

    @Test
    void idempotencyReceipt_survivesFullRestartAndReplaysOriginal201WithoutDuplicateAudit() throws Exception {
        DocumentCreateApiIntegrationTest.Fixture fixture;
        String payload;
        String originalBody;
        String originalLocation;

        try (var app1 = startApp()) {
            int port1 = ((WebServerApplicationContext) app1).getWebServer().getPort();
            fixture = DocumentCreateApiIntegrationTest.seedActiveCollection();
            payload = DocumentCreateApiIntegrationTest.validJson(
                    "  Restart   Safe   Title ", fixture.collection(), fixture.repository());
            var created = DocumentCreateApiIntegrationTest.post(
                    port1,
                    fixture.workspace(),
                    DocumentCreateApiIntegrationTest.token(fixture),
                    payload,
                    "restart-idem-1",
                    "application/json",
                    "application/json");
            assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
            originalBody = created.body();
            originalLocation = created.headers().firstValue("Location").orElseThrow();
        }

        try (var app2 = startApp()) {
            int port2 = ((WebServerApplicationContext) app2).getWebServer().getPort();
            var replayed = DocumentCreateApiIntegrationTest.post(
                    port2,
                    fixture.workspace(),
                    DocumentCreateApiIntegrationTest.token(fixture),
                    payload,
                    "restart-idem-1",
                    "application/json",
                    "application/json");
            assertThat(replayed.statusCode()).as(replayed.body()).isEqualTo(201);
            assertThat(replayed.body()).isEqualTo(originalBody);
            assertThat(replayed.headers().firstValue("Location")).contains(originalLocation);
        }

        assertThat(DocumentCreateApiIntegrationTest.documentCount(fixture.tenant())).isEqualTo(1L);
        assertThat(DocumentCreateApiIntegrationTest.receiptCount(fixture.tenant())).isEqualTo(1L);
        assertThat(DocumentCreateApiIntegrationTest.auditCount(fixture.tenant())).isEqualTo(1L);
    }
}
