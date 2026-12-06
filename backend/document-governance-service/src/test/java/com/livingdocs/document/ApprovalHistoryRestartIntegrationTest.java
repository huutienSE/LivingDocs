package com.livingdocs.document;

import com.livingdocs.document.controller.VersionEtags;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.json.JsonMapper;
import static com.livingdocs.document.ManagerDecisionApiIntegrationTest.fixture;
import static com.livingdocs.document.ManagerDecisionApiIntegrationTest.token;
import static org.assertj.core.api.Assertions.*;

class ApprovalHistoryRestartIntegrationTest extends PostgresTestSupport {
    private ConfigurableApplicationContext start() {
        var options = new HashMap<String, Object>(properties());
        options.put("server.port", 0);
        options.put("spring.config.import", "");
        String[] args = options.entrySet().stream()
                .map(e -> "--" + e.getKey() + "=" + e.getValue())
                .toArray(String[]::new);
        return new SpringApplicationBuilder(DocumentGovernanceServiceApplication.class,
                ReviewSourceValidationTestConfiguration.class).run(args);
    }

    @Test
    void approvalHistory_remainsIdenticalAcrossApplicationAndPoolRestart() throws Exception {
        var http = HttpClient.newHttpClient();
        ManagerDecisionApiIntegrationTest.Fixture f;
        String readerToken;
        String beforeRestart;

        try (var first = start()) {
            f = fixture();
            ReviewAuthorityTestServer.CONTEXTS.put(f.author(), ReviewAuthorityTestServer.context(f.author(), f.tenant(),
                    List.of(ReviewAuthorityTestServer.grant(f.workspace(), List.of("DEVELOPER"),
                            List.of("DOCUMENT_READ", "WORKSPACE_VIEW"), List.of(f.repository())))));
            readerToken = token(f.author());
            int port = ((WebServerApplicationContext) first).getWebServer().getPort();
            String payload = first.getBean(JsonMapper.class).writeValueAsString(Map.of(
                    "decision", "FINAL_APPROVE",
                    "reason", "Verified before restart",
                    "evidenceRefs", List.of(f.evidence())));
            var decided = http.send(HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + f.version() + "/manager-decisions"))
                    .header("Authorization", "Bearer " + token(f.manager()))
                    .header("Content-Type", "application/json")
                    .header("If-Match", VersionEtags.format(f.version(), 0))
                    .header("Idempotency-Key", "hist-restart-approve")
                    .POST(HttpRequest.BodyPublishers.ofString(payload)).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(decided.statusCode()).as(decided.body()).isEqualTo(200);

            var response = ApprovalHistoryApiIntegrationTest.getAt(port, f.version(), readerToken);
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
            beforeRestart = response.body();
        }

        try (var restarted = start()) {
            int port = ((WebServerApplicationContext) restarted).getWebServer().getPort();
            var response = ApprovalHistoryApiIntegrationTest.getAt(port, f.version(), readerToken);
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
            assertThat(response.body()).isEqualTo(beforeRestart);
        }
    }
}
