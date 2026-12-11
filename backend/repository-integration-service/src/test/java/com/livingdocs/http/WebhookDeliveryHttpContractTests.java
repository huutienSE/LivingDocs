package com.livingdocs.http;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.livingdocs.client.GitHubInstallationTokenProvider;
import com.livingdocs.client.GitHubInstallationTokenProvider.RepositoryAccess;
import com.livingdocs.client.GitHubSourceClient;
import com.livingdocs.client.GitHubSourceClient.CommitObservation;
import com.livingdocs.repository.EffectiveTriggerPolicyStore;
import com.livingdocs.webhook.EffectiveTriggerPolicy;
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
import java.util.concurrent.atomic.AtomicBoolean;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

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
    @MockitoSpyBean private EffectiveTriggerPolicyStore policyStore;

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

        // Signed fork PR -> 202 ACCEPTED + PR_VERIFICATION outbox event with fork headRepository
        long forkRepoId = 99999L;
        var prCommit = Mockito.mock(CommitObservation.class);
        when(prCommit.getQueriedRepositoryId()).thenReturn(Long.parseLong(externalRepoId));
        when(prCommit.getSourceRepositoryId()).thenReturn(forkRepoId);
        when(prCommit.getSha()).thenReturn(SHA_B);
        when(prCommit.getBaseRef()).thenReturn("refs/heads/main");
        when(prCommit.getBaseSha()).thenReturn(SHA_A);
        when(prCommit.getHeadRepositoryFullName()).thenReturn("fork-user/livingdocs-core");
        when(prCommit.getHeadRef()).thenReturn("refs/heads/topic");
        String mergeBase = "c".repeat(40);
        when(prCommit.getMergeBaseSha()).thenReturn(mergeBase);
        when(github.readOpenPullRequest(access, 42)).thenReturn(Optional.of(prCommit));
        byte[] prBody = ("""
                {"installation":{"id":%s},"repository":{"id":%s},"action":"opened","number":42,
                 "pull_request":{"number":42,"state":"open",
                   "base":{"repo":{"id":%s},"ref":"main","sha":"%s"},
                   "head":{"repo":{"id":%d},"sha":"%s"}}}
                """).formatted(installId, externalRepoId, externalRepoId, SHA_A, forkRepoId, SHA_B)
                .getBytes(StandardCharsets.UTF_8);

        mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(prBody))
                        .header("X-GitHub-Event", "pull_request")
                        .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                        .content(prBody))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.outcome").value("ACCEPTED"))
                .andExpect(jsonPath("$.acceptedCount").value(1));

        new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", f.tenant().toString()).getSingleResult();
            String prPayload = (String) em.createNativeQuery("""
                    SELECT payload::text FROM repository.repository_event_outbox
                    WHERE tenant_id = :t ORDER BY created_at DESC LIMIT 1
                    """).setParameter("t", f.tenant()).getSingleResult();
            assertTrue(prPayload.contains("\"PR_VERIFICATION\""));
            assertTrue(prPayload.contains("\"fork-user\""));
            Object[] head = (Object[]) em.createNativeQuery("""
                    SELECT head_ref, merge_base_sha, source_revision FROM repository.source_target_heads
                    WHERE tenant_id = :t AND target_kind = 'PR' AND target_ref = '42'
                    """).setParameter("t", f.tenant()).getSingleResult();
            assertEquals("refs/heads/topic", head[0]);
            assertEquals(mergeBase, head[1]);
            assertEquals(((Number) head[2]).longValue(), new JsonMapper().readTree(prPayload)
                    .path("source").path("targetGeneration").asLong());
        });
    }

    private static ResultActions expectProblem(ResultActions actions, int status, String code) throws Exception {
        return actions.andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.type").isString())
                .andExpect(jsonPath("$.title").isString())
                .andExpect(jsonPath("$.status").value(status))
                .andExpect(jsonPath("$.detail").isString())
                .andExpect(jsonPath("$.code").value(code))
                .andExpect(jsonPath("$.correlationId").isString());
    }

    @Test
    void rejectsForgedSignatureMalformedPayloadOversizedBodyAndWrongMethod() throws Exception {
        String installId = Integer.toString(EXT_SEQ.incrementAndGet());
        String externalRepoId = Integer.toString(EXT_SEQ.incrementAndGet());
        BindingFixture isolated = seedBinding(installId, externalRepoId);

        byte[] body = ("""
                {"installation":{"id":%s},"repository":{"id":%s},
                 "ref":"refs/heads/main","before":"%s","after":"%s","created":false,"deleted":false,"forced":false}
                """).formatted(installId, externalRepoId, SHA_A, SHA_B).getBytes(StandardCharsets.UTF_8);

        // Missing signature -> 401 RFC 9457 without Bearer challenge
        expectProblem(mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                        .content(body)), 401, "WEBHOOK_SIGNATURE_INVALID")
                .andExpect(header().doesNotExist("WWW-Authenticate"));

        // Forged HMAC -> 401 RFC 9457 without Bearer challenge
        expectProblem(mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", "sha256=" + "0".repeat(64))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                        .content(body)), 401, "WEBHOOK_SIGNATURE_INVALID")
                .andExpect(header().doesNotExist("WWW-Authenticate"));

        // 1-byte mutation -> 401
        byte[] mutated = (new String(body, StandardCharsets.UTF_8) + " ").getBytes(StandardCharsets.UTF_8);
        expectProblem(mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(body))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                        .content(mutated)), 401, "WEBHOOK_SIGNATURE_INVALID");

        // Oversized body (>4096) -> 413
        byte[] oversized = ("{\"pad\":\"" + "x".repeat(4200) + "\"}").getBytes(StandardCharsets.UTF_8);
        expectProblem(mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(oversized))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                        .content(oversized)), 413, "PAYLOAD_TOO_LARGE");

        // Oversized headers (>16 KiB) -> 413
        expectProblem(mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(body))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                        .header("X-Extra-Oversized", "x".repeat(17000))
                        .content(body)), 413, "PAYLOAD_TOO_LARGE");

        // Unsupported / wildcard Content-Type -> 415
        expectProblem(mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.TEXT_PLAIN)
                        .header("X-Hub-Signature-256", sign(body))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                        .content(body)), 415, "UNSUPPORTED_MEDIA_TYPE");
        expectProblem(mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.ALL)
                        .header("X-Hub-Signature-256", sign(body))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                        .content(body)), 415, "UNSUPPORTED_MEDIA_TYPE");

        // Invalid delivery header -> 400
        expectProblem(mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(body))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", "not-a-uuid")
                        .content(body)), 400, "INVALID_REQUEST");

        // Missing secret file -> 503 WEBHOOK_SECRET_UNAVAILABLE
        Path backup = SECRET_FILE.resolveSibling(SECRET_FILE.getFileName() + ".bak");
        Files.move(SECRET_FILE, backup);
        try {
            expectProblem(mvc.perform(post("/integrations/github/webhooks")
                            .contentType(MediaType.APPLICATION_JSON)
                            .header("X-Hub-Signature-256", sign(body))
                            .header("X-GitHub-Event", "push")
                            .header("X-GitHub-Delivery", UUID.randomUUID().toString())
                            .content(body)), 503, "WEBHOOK_SECRET_UNAVAILABLE");
        } finally {
            Files.move(backup, SECRET_FILE);
        }

        // Wrong HTTP method -> 405 Allow: POST
        expectProblem(mvc.perform(get("/integrations/github/webhooks")), 405, "METHOD_NOT_ALLOWED")
                .andExpect(header().string("Allow", "POST"));

        // Non-existent subpath must NOT return 405 with Allow: GET, POST
        mvc.perform(post("/integrations/github/webhooks/extra")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("Allow"));

        // Zero DB side effects for rejected requests
        new TransactionTemplate(txManager).executeWithoutResult(tx -> {
            em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", isolated.tenant().toString()).getSingleResult();
            assertEquals(0L, ((Number) em.createNativeQuery(
                    "SELECT count(*) FROM repository.webhook_deliveries WHERE tenant_id = :t")
                    .setParameter("t", isolated.tenant()).getSingleResult()).longValue());
            assertEquals(0L, ((Number) em.createNativeQuery(
                    "SELECT count(*) FROM repository.webhook_occurrences WHERE tenant_id = :t")
                    .setParameter("t", isolated.tenant()).getSingleResult()).longValue());
            assertEquals(0L, ((Number) em.createNativeQuery(
                    "SELECT count(*) FROM repository.repository_event_outbox WHERE tenant_id = :t")
                    .setParameter("t", isolated.tenant()).getSingleResult()).longValue());
        });
    }

    @Test
    void returns503WhenMultiTenantFanoutPartiallyFailsAndAllowsSafeRetry() throws Exception {
        String installId = Integer.toString(EXT_SEQ.incrementAndGet());
        String externalRepoId = Integer.toString(EXT_SEQ.incrementAndGet());
        BindingFixture f1 = seedBinding(installId, externalRepoId);
        BindingFixture f2 = seedBinding(installId, externalRepoId);
        BindingFixture firstTenant = f1.tenant().compareTo(f2.tenant()) <= 0 ? f1 : f2;
        BindingFixture secondTenant = f1.tenant().compareTo(f2.tenant()) <= 0 ? f2 : f1;

        var access = Mockito.mock(RepositoryAccess.class);
        when(access.getFullName()).thenReturn("livingdocs-org/livingdocs-core");
        when(access.getRepositoryId()).thenReturn(Long.parseLong(externalRepoId));
        when(tokens.openRepository(any(), eq(installId), eq(externalRepoId), any(), any())).thenReturn(access);
        when(github.readBranch(access, "refs/heads/main"))
                .thenReturn(Optional.of(new CommitObservation(Long.parseLong(externalRepoId),
                        Long.parseLong(externalRepoId), SHA_B, null, null)));

        // Post-commit partial failure: firstTenant commits in admitTenant(), secondTenant trips policy fence -> 503
        AtomicBoolean bumpPolicy = new AtomicBoolean(true);
        doAnswer(inv -> {
            EffectiveTriggerPolicy policy = (EffectiveTriggerPolicy) inv.callRealMethod();
            if (bumpPolicy.compareAndSet(true, false)) {
                var rwTx = new TransactionTemplate(txManager);
                rwTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
                rwTx.executeWithoutResult(tx -> {
                    em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                            .setParameter("tenant", secondTenant.tenant().toString()).getSingleResult();
                    em.createNativeQuery("""
                            INSERT INTO repository.trigger_policy_revisions (tenant_id, scope_type, scope_ref, revision, rules)
                            VALUES (:t, 'REPOSITORY', :r, 2, CAST('{"prVerification":"MANDATORY","commitAutomation":true,"mergeAutomation":true}' AS jsonb))
                            """).setParameter("t", secondTenant.tenant()).setParameter("r", secondTenant.repoId()).executeUpdate();
                });
            }
            return policy;
        }).when(policyStore).read(eq(secondTenant.tenant()), any(), any());

        String deliveryId = UUID.randomUUID().toString();
        byte[] pushBody = ("""
                {"installation":{"id":%s},"repository":{"id":%s,"full_name":"livingdocs-org/livingdocs-core"},
                 "ref":"refs/heads/main","before":"%s","after":"%s","created":false,"deleted":false,"forced":false}
                """).formatted(installId, externalRepoId, SHA_A, SHA_B).getBytes(StandardCharsets.UTF_8);

        expectProblem(mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(pushBody))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", deliveryId)
                        .content(pushBody)), 503, "WEBHOOK_ADMISSION_UNAVAILABLE");

        // First tenant committed; second tenant has 0 rows
        assertEquals(1L, countOutboxRows(firstTenant.tenant()));
        assertEquals(0L, countOutboxRows(secondTenant.tenant()));

        // Retry with identical deliveryId: first tenant is deduplicated (still 1 row), second tenant now admits
        mvc.perform(post("/integrations/github/webhooks")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Hub-Signature-256", sign(pushBody))
                        .header("X-GitHub-Event", "push")
                        .header("X-GitHub-Delivery", deliveryId)
                        .content(pushBody))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.outcome").value("ACCEPTED"))
                .andExpect(jsonPath("$.acceptedCount").value(1));

        assertEquals(1L, countOutboxRows(firstTenant.tenant()));
        assertEquals(1L, countOutboxRows(secondTenant.tenant()));
    }

    private long countOutboxRows(UUID tenant) {
        return new TransactionTemplate(txManager).execute(tx -> {
            em.createNativeQuery("SELECT set_config('app.tenant_id', :tenant, true)")
                    .setParameter("tenant", tenant.toString()).getSingleResult();
            return ((Number) em.createNativeQuery(
                    "SELECT count(*) FROM repository.repository_event_outbox WHERE tenant_id = :t")
                    .setParameter("t", tenant).getSingleResult()).longValue();
        });
    }
}
