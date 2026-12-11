package com.livingdocs.identity;

import com.livingdocs.identity.security.JwtTokenIssuer;
import com.livingdocs.identity.service.RegistrationService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("db")
@Testcontainers
class UserProfileIntegrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17")
            .withDatabaseName("livingdocs").withUsername("postgres").withPassword("postgres")
            .withInitScript("s01-test-schema.sql");
    private static final KeyPaths KEYS = keys();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("DB_URL", POSTGRES::getJdbcUrl);
        registry.add("DB_SCHEMA", () -> "identity");
        registry.add("DB_USERNAME", () -> "ld_s01_app");
        registry.add("DB_PASSWORD", () -> "test_app_password");
        registry.add("FLYWAY_USERNAME", POSTGRES::getUsername);
        registry.add("FLYWAY_PASSWORD", POSTGRES::getPassword);
        registry.add("livingdocs.security.jwt.private-key-path", () -> KEYS.privatePath().toString());
        registry.add("livingdocs.security.jwt.public-key-path", () -> KEYS.publicPath().toString());
    }

    @Autowired MockMvc mvc;
    @Autowired RegistrationService registration;
    @Autowired JwtTokenIssuer tokens;

    @Test
    void getSynthesizesEmptyProfileWithoutWritingAndReturnsFrontendShape() throws Exception {
        UUID identity = identity();

        mvc.perform(get("/api/v1/users/me").header("Authorization", bearer(identity)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("USER_PROFILE_LOADED"))
                .andExpect(jsonPath("$.data.identityId").value(identity.toString()))
                .andExpect(jsonPath("$.data.email").value(email(identity)))
                .andExpect(jsonPath("$.data.displayName").value((Object) null))
                .andExpect(jsonPath("$.data.activeTenantId").value((Object) null));

        assertThat(admin().queryForObject(
                "SELECT count(*) FROM identity.user_profiles WHERE identity_id = ?", Integer.class, identity)).isZero();
    }

    @Test
    void getResolvesTheCurrentActiveTenant() throws Exception {
        UUID identity = identity();
        UUID tenant = UUID.randomUUID();
        JdbcTemplate admin = admin();
        admin.update("INSERT INTO identity.tenants(tenant_id, name) VALUES (?, 'Profile tenant')", tenant);
        admin.update("INSERT INTO identity.tenant_memberships(tenant_id, identity_id) VALUES (?, ?)", tenant, identity);

        mvc.perform(get("/api/v1/users/me").header("Authorization", bearer(identity)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.activeTenantId").value(tenant.toString()));
    }

    @Test
    void patchTrimsPersistsAndReturnsTheUpdatedProfile() throws Exception {
        UUID identity = identity();

        mvc.perform(patch("/api/v1/users/me").header("Authorization", bearer(identity))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"displayName\":\"  Alice Chen  \"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("USER_PROFILE_UPDATED"))
                .andExpect(jsonPath("$.data.displayName").value("Alice Chen"));

        assertThat(admin().queryForObject("""
                SELECT display_name FROM identity.user_profiles WHERE identity_id = ?
                """, String.class, identity)).isEqualTo("Alice Chen");
        mvc.perform(get("/api/v1/users/me").header("Authorization", bearer(identity)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.displayName").value("Alice Chen"));
    }

    @Test
    void concurrentFirstPatchesUpsertOneRowWithoutUniqueConstraintFailure() throws Exception {
        UUID identity = identity();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<Future<Integer>> requests = List.of("Alice", "Bob").stream()
                    .map(name -> executor.submit(() -> {
                        start.await();
                        return mvc.perform(patch("/api/v1/users/me").header("Authorization", bearer(identity))
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content("{\"displayName\":\"" + name + "\"}"))
                                .andReturn().getResponse().getStatus();
                    })).toList();
            start.countDown();
            assertThat(requests.get(0).get(20, TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(requests.get(1).get(20, TimeUnit.SECONDS)).isEqualTo(200);
        } finally {
            executor.shutdownNow();
        }
        assertThat(admin().queryForObject(
                "SELECT count(*) FROM identity.user_profiles WHERE identity_id = ?", Integer.class, identity)).isEqualTo(1);
    }

    @Test
    void invalidProfilePatchAndNonJsonContentHaveStableProblemResponses() throws Exception {
        UUID identity = identity();
        String[] invalidBodies = {
                "{}", "{\"displayName\":null}", "{\"displayName\":\"   \"}",
                "{\"displayName\":\"" + "x".repeat(121) + "\"}",
                "{\"displayName\":\"Alice\",\"identityId\":\"" + UUID.randomUUID() + "\"}"
        };
        for (String body : invalidBodies) {
            mvc.perform(patch("/api/v1/users/me").header("Authorization", bearer(identity))
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mvc.perform(patch("/api/v1/users/me").header("Authorization", bearer(identity))
                        .contentType(MediaType.TEXT_PLAIN).content("displayName=Alice"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    void authenticationTokenLifecycleAndDisabledIdentityAreEnforced() throws Exception {
        mvc.perform(get("/api/v1/users/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        UUID revoked = identity();
        admin().update("UPDATE identity.identities SET authn_version = 1 WHERE identity_id = ?", revoked);
        mvc.perform(get("/api/v1/users/me").header("Authorization", bearer(revoked)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCESS_TOKEN_REVOKED"));

        UUID disabled = identity();
        admin().update("UPDATE identity.identities SET status = 'DISABLED' WHERE identity_id = ?", disabled);
        mvc.perform(get("/api/v1/users/me").header("Authorization", bearer(disabled)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("IDENTITY_INACTIVE"));
    }

    private UUID identity() {
        return registration.registerLocal("liv204-profile-" + UUID.randomUUID() + "@example.test",
                "A-secure-password-123");
    }

    private String bearer(UUID identity) {
        return "Bearer " + tokens.issue(identity);
    }

    private String email(UUID identity) {
        return admin().queryForObject("SELECT email FROM identity.identities WHERE identity_id = ?", String.class, identity);
    }

    private JdbcTemplate admin() {
        return new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "postgres", "postgres"));
    }

    private static KeyPaths keys() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            var pair = generator.generateKeyPair();
            return new KeyPaths(pem("PRIVATE KEY", pair.getPrivate().getEncoded()),
                    pem("PUBLIC KEY", pair.getPublic().getEncoded()));
        } catch (Exception ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static Path pem(String type, byte[] encoded) throws Exception {
        Path file = Files.createTempFile("liv204-profile-jwt-", ".pem");
        Files.writeString(file, "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encoded)
                + "\n-----END " + type + "-----\n", StandardCharsets.US_ASCII);
        file.toFile().deleteOnExit();
        return file;
    }

    private record KeyPaths(Path privatePath, Path publicPath) {}
}
