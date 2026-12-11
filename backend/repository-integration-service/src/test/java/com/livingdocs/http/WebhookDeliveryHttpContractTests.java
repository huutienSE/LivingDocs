package com.livingdocs.http;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.livingdocs.client.GitHubInstallationTokenProvider;
import com.livingdocs.client.GitHubInstallationTokenProvider.RepositoryAccess;
import com.livingdocs.client.GitHubSourceClient;
import com.livingdocs.client.GitHubSourceClient.CommitObservation;
import com.livingdocs.entity.GithubConnectionEntity;
import com.livingdocs.entity.RepositoryConnectionEntity;
import com.livingdocs.entity.TrackedBranchEntity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest(properties = {
        "livingdocs.webhook.admission.enabled=true",
        "livingdocs.webhook.max-body-bytes=4096",
        "livingdocs.source.lookup.github-ready-statuses=CONNECTED",
        "livingdocs.source.http.allow-insecure-transport=true"
})
@ActiveProfiles("db")
@AutoConfigureMockMvc
class WebhookDeliveryHttpContractTests {
    private static final boolean EXTERNAL_DB = System.getenv().getOrDefault("DB_URL", "").startsWith("jdbc:postgresql:");
    private static final PostgreSQLContainer DATABASE = EXTERNAL_DB ? null
            : new PostgreSQLContainer("postgres:17").withDatabaseName("s02_webhook_http_test")
                    .withUsername("postgres").withPassword("test-only");
    private static final Path SECRET_FILE;
    private static final byte[] SECRET_BYTES = "http-contract-test-webhook-secret".getBytes(StandardCharsets.UTF_8);
    private static final AtomicInteger EXT_SEQ = new AtomicInteger(70000);
    private static final String SHA_A = "a".repeat(40);
    private static final String SHA_B = "b".repeat(40);

    static {
        try {
            SECRET_FILE = Files.createTempFile("livingdocs-webhook-secret-", ".key");
            Files.write(SECRET_FILE, SECRET_BYTES);
            SECRET_FILE.toFile().deleteOnExit();
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
        if (DATABASE != null) {
            DATABASE.start();
            try (var connection = DriverManager.getConnection(DATABASE.getJdbcUrl(), "postgres", "test-only");
                 var statement = connection.createStatement()) {
                statement.execute("CREATE ROLE ld_s02_migrator LOGIN PASSWORD 'test-only'");
                statement.execute("CREATE ROLE ld_s02_app LOGIN PASSWORD 'test-only'");
                statement.execute("GRANT CONNECT ON DATABASE s02_webhook_http_test TO ld_s02_migrator, ld_s02_app");
                statement.execute("CREATE SCHEMA repository AUTHORIZATION ld_s02_migrator");
                statement.execute("GRANT USAGE ON SCHEMA repository TO ld_s02_app");
            } catch (SQLException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("livingdocs.webhook.admission.secret-path", () -> SECRET_FILE.toAbsolutePath().toString());
        if (DATABASE == null) {
            return;
        }
        registry.add("spring.datasource.url", DATABASE::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "ld_s02_app");
        registry.add("spring.datasource.password", () -> "test-only");
        registry.add("spring.flyway.url", DATABASE::getJdbcUrl);
        registry.add("spring.flyway.user", () -> "ld_s02_migrator");
        registry.add("spring.flyway.password", () -> "test-only");
    }

    @Autowired private MockMvc mvc;
    @PersistenceContext private EntityManager em;
    @Autowired private PlatformTransactionManager txManager;
    @MockitoBean private GitHubInstallationTokenProvider tokens;
    @MockitoBean private GitHubSourceClient github;

    private record BindingFixture(UUID tenant, UUID workspace, UUID repoId, String installId, String externalRepoId) {}

    private BindingFixture seedBinding(String installId, String externalRepoId) {
        UUID tenant = UUID.randomUUID();
        UUID workspace = UUID.randomUUID();
        UUID githubId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", tenant.toString()).getSingleResult();
            em.createNativeQuery("""
                    INSERT INTO repository.github_connections
                        (github_connection_id, tenant_id, external_installation_ref, credential_ref, status)
                    VALUES (:gh, :tenant, :install, 'fixture-pem', 'CONNECTED')
                    """).setParameter("gh", githubId).setParameter("tenant", tenant)
                    .setParameter("install", installId).executeUpdate();

            em.createNativeQuery("""
                    INSERT INTO repository.repository_connections
                        (repository_connection_id, tenant_id, workspace_id, github_connection_id, external_repo_id, default_branch, status)
                    VALUES (:repo, :tenant, :ws, :gh, :extRepo, 'refs/heads/main', 'ACTIVE')
                    """).setParameter("repo", repoId).setParameter("tenant", tenant).setParameter("ws", workspace)
                    .setParameter("gh", githubId).setParameter("extRepo", externalRepoId).executeUpdate();

            em.createNativeQuery("""
                    INSERT INTO repository.tracked_branches
                        (tracked_branch_id, tenant_id, repository_connection_id, ref_name, active)
                    VALUES (:tb, :tenant, :repo, 'refs/heads/main', true)
                    """).setParameter("tb", UUID.randomUUID()).setParameter("tenant", tenant)
                    .setParameter("repo", repoId).executeUpdate();

            em.createNativeQuery("""
                    INSERT INTO repository.trigger_policy_revisions (tenant_id, scope_type, scope_ref, revision, rules)
                    VALUES (:tenant, 'REPOSITORY', :repo, 1, CAST('{"prVerification":"MANDATORY","commitAutomation":true,"mergeAutomation":true}' AS jsonb))
                    """).setParameter("tenant", tenant).setParameter("repo", repoId).executeUpdate();
            em.flush();
        });
        return new BindingFixture(tenant, workspace, repoId, installId, externalRepoId);
    }

    private static String sign(byte[] body) throws Exception {
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET_BYTES, "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
    }

    @Test
    void acceptsSignedPushAndPullRequestAndDeduplicatesRetries() throws Exception {
        String installId = Integer.toString(EXT_SEQ.incrementAndGet());
        String externalRepoId = Integer.toString(EXT_SEQ.incrementAndGet());
        BindingFixture f = seedBinding(installId, externalRepoId);

        var access = Mockito.mock(RepositoryAccess.class);
        when(access.getFullName()).thenReturn("livingdocs-org/livingdocs-core");
        when(access.getRepositoryId()).thenReturn(Long.parseLong(externalRepoId));
        when(tokens.openRepository(any(), eq(installId), eq(externalRepoId), any(), any())).thenReturn(access);
        when(github.readBranch(access, "refs/heads/main"))
                .thenReturn(Optional.of(new CommitObservation(Long.parseLong(externalRepoId),
                        Long.parseLong(externalRepoId), SHA_B, null, null)));

        String deliveryId = UUID.randomUUID().toString();
        byte[] pushBody = ("""
                {"installation":{"id":%s},"repository":{"id":%s,"full_name":"livingdocs-org/livingdocs-core"},
                 "ref":"refs/heads/main","before":"%s","after":"%s","created":false,"deleted":false,"forced":false}
                """).formatted(installId, externalRepoId, SHA_A, SHA_B).getBytes(StandardCharsets.UTF_8);

        mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(pushBody))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", deliveryId)
                        .content(pushBody))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.deliveryId").value(deliveryId))
                .andExpect(jsonPath("$.outcome").value("ACCEPTED"))
                .andExpect(jsonPath("$.acceptedCount").value(1))
                .andExpect(jsonPath("$.tenantId").doesNotExist());

        // Replay same deliveryId -> DUPLICATE
        mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(pushBody))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", deliveryId)
                        .content(pushBody))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.outcome").value("DUPLICATE"))
                .andExpect(jsonPath("$.acceptedCount").value(0));

        // Ignored event (ping) -> 202 IGNORED
        byte[] pingBody = """
                {"zen":"Keep it logically awesome.","installation":{"id":%s},"repository":{"id":%s}}
                """.formatted(installId, externalRepoId).getBytes(StandardCharsets.UTF_8);
        mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(pingBody))
                        .header("X-GitHub-Event", "ping")
                        .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                        .content(pingBody))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.outcome").value("IGNORED"))
                .andExpect(jsonPath("$.acceptedCount").value(0));

        // Verify outbox row committed for tenant
        new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", f.tenant().toString()).getSingleResult();
            Number count = (Number) em.createNativeQuery(
                    "SELECT count(*) FROM repository.repository_event_outbox WHERE tenant_id = :t")
                    .setParameter("t", f.tenant()).getSingleResult();
            assertEquals(1L, count.longValue());
        });
    }

    @Test
    void rejectsForgedSignatureMalformedPayloadOversizedBodyAndWrongMethod() throws Exception {
        byte[] body = "{\"installation\":{\"id\":42},\"repository\":{\"id\":51}}".getBytes(StandardCharsets.UTF_8);

        // Forged HMAC -> 401 RFC 9457 without Bearer challenge
        mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", "sha256=" + "0".repeat(64))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("WWW-Authenticate"))
                .andExpect(jsonPath("$.code").value("WEBHOOK_SIGNATURE_INVALID"));

        // 1-byte mutation -> 401
        byte[] mutated = "{\"installation\":{\"id\":42},\"repository\":{\"id\":51}} ".getBytes(StandardCharsets.UTF_8);
        mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(body))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                        .content(mutated))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("WEBHOOK_SIGNATURE_INVALID"));

        // Oversized body (>4096) -> 413
        byte[] oversized = ("{\"pad\":\"" + "x".repeat(4200) + "\"}").getBytes(StandardCharsets.UTF_8);
        mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(oversized))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                        .content(oversized))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        // Invalid delivery header -> 400
        mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(body))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", "not-a-uuid")
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        // Wrong HTTP method -> 405 Allow: POST
        mvc.perform(get("/integrations/github/webhooks"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", "POST"));
    }

    @Test
    void returns503WhenMultiTenantFanoutPartiallyFailsAndAllowsSafeRetry() throws Exception {
        String installId = Integer.toString(EXT_SEQ.incrementAndGet());
        String externalRepoId = Integer.toString(EXT_SEQ.incrementAndGet());
        BindingFixture f1 = seedBinding(installId, externalRepoId);
        BindingFixture f2 = seedBinding(installId, externalRepoId);

        var access = Mockito.mock(RepositoryAccess.class);
        when(access.getFullName()).thenReturn("livingdocs-org/livingdocs-core");
        when(access.getRepositoryId()).thenReturn(Long.parseLong(externalRepoId));
        when(tokens.openRepository(any(), eq(installId), eq(externalRepoId), any(), any()))
                .thenReturn(access)
                .thenThrow(new IllegalStateException("Transient GitHub failure"))
                .thenReturn(access)
                .thenReturn(access);
        when(github.readBranch(access, "refs/heads/main"))
                .thenReturn(Optional.of(new CommitObservation(Long.parseLong(externalRepoId),
                        Long.parseLong(externalRepoId), SHA_B, null, null)));

        String deliveryId = UUID.randomUUID().toString();
        byte[] pushBody = ("""
                {"installation":{"id":%s},"repository":{"id":%s,"full_name":"livingdocs-org/livingdocs-core"},
                 "ref":"refs/heads/main","before":"%s","after":"%s","created":false,"deleted":false,"forced":false}
                """).formatted(installId, externalRepoId, SHA_A, SHA_B).getBytes(StandardCharsets.UTF_8);

        mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(pushBody))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", deliveryId)
                        .content(pushBody))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("WEBHOOK_ADMISSION_UNAVAILABLE"));

        // Retry with same deliveryId succeeds when transient error resolves
        mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(pushBody))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", deliveryId)
                        .content(pushBody))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.outcome").value("ACCEPTED"))
                .andExpect(jsonPath("$.acceptedCount").value(2));
    }
}
