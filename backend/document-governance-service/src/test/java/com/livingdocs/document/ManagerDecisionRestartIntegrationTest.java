package com.livingdocs.document;

import com.livingdocs.document.controller.VersionEtags;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.json.JsonMapper;
import static com.livingdocs.document.ManagerDecisionApiIntegrationTest.fixture;
import static com.livingdocs.document.ManagerDecisionApiIntegrationTest.token;
import static com.livingdocs.document.ReviewApiIntegrationTest.scalar;
import static org.assertj.core.api.Assertions.*;

class ManagerDecisionRestartIntegrationTest extends PostgresTestSupport {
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
    void managerFinalApproveAndIdempotentReplay_surviveApplicationRestartWithSameDatabase() throws Exception {
        var http = HttpClient.newHttpClient();
        ManagerDecisionApiIntegrationTest.Fixture f;
        String managerToken;
        String payload;
        String originalBody;
        String originalEtag;

        try (var first = start()) {
            f = fixture();
            managerToken = token(f.manager());
            payload = first.getBean(JsonMapper.class).writeValueAsString(Map.of(
                    "decision", "FINAL_APPROVE",
                    "reason", "Approved before restart",
                    "evidenceRefs", List.of(f.evidence())));
            int port = ((WebServerApplicationContext) first).getWebServer().getPort();
            var response = http.send(post(port, f.version(), managerToken, payload), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
            originalBody = response.body();
            originalEtag = response.headers().firstValue("ETag").orElseThrow();
        }

        try (var restarted = start()) {
            int port = ((WebServerApplicationContext) restarted).getWebServer().getPort();
            var repo = restarted.getBean(com.livingdocs.document.repository.DocumentVersionRepository.class);
            var tx = new org.springframework.transaction.support.TransactionTemplate(
                    restarted.getBean(org.springframework.transaction.PlatformTransactionManager.class));

            var persisted = tx.execute(status -> {
                repo.setTenant(f.tenant());
                return repo.find(f.version(), f.tenant(), false).orElseThrow();
            });
            assertThat(persisted.state().name()).isEqualTo("APPROVED");
            assertThat(persisted.reviewStage()).isNull();
            assertThat(persisted.revision()).isEqualTo(1L);

            var retry = http.send(post(port, f.version(), managerToken, payload), HttpResponse.BodyHandlers.ofString());
            assertThat(retry.statusCode()).as(retry.body()).isEqualTo(200);
            assertThat(retry.body()).isEqualTo(originalBody);
            assertThat(retry.headers().firstValue("ETag")).contains(originalEtag);

            assertThat(scalar("SELECT count(*) FROM document.approval_decisions WHERE document_version_id=?", f.version())).isEqualTo(1L);
            assertThat(scalar("SELECT count(*) FROM document.document_audits WHERE document_version_id=?", f.version())).isEqualTo(1L);
            assertThat(scalar("SELECT action FROM document.document_audits WHERE document_version_id=?", f.version()))
                    .isEqualTo("MANAGER_FINAL_APPROVE");
            assertThat(scalar("SELECT metadata->'sourceValidation'->>'validationId' FROM document.document_audits WHERE document_version_id=?", f.version()))
                    .isEqualTo("test-validation-" + f.version());
            assertThat(scalar("SELECT metadata->'authorization'->>'action' FROM document.document_audits WHERE document_version_id=?", f.version()))
                    .isEqualTo("DOCUMENT_FINAL_APPROVE");
            assertThat(restarted.getBean(ReviewSourceValidationTestConfiguration.TestValidator.class).calls(f.version())).isZero();
        }
    }

    private HttpRequest post(int port, UUID versionId, String token, String payload) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/document-versions/" + versionId + "/manager-decisions"))
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .header("If-Match", VersionEtags.format(versionId, 0))
                .header("Idempotency-Key", "manager-survives-restart")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
    }
}
