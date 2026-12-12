package com.livingdocs.identity;

import com.livingdocs.identity.security.JwtTokenIssuer;
import com.livingdocs.identity.service.RegistrationService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.UUID;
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
class NotificationPreferencesIntegrationTest {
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
    void getReturnsCanonicalDefaultsWithoutCreatingARow() throws Exception {
        UUID identity = identity();

        mvc.perform(get("/api/v1/users/me/notification-preferences").header("Authorization", bearer(identity)))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("NOTIFICATION_PREFERENCES_LOADED"))
                .andExpect(jsonPath("$.data.inAppEnabled").value(true))
                .andExpect(jsonPath("$.data.emailEnabled").value(true))
                .andExpect(jsonPath("$.data.digestFrequency").value("IMMEDIATE"))
                .andExpect(jsonPath("$.data.events.driftDetected").value(true))
                .andExpect(jsonPath("$.data.events.reviewRequested").value(true))
                .andExpect(jsonPath("$.data.events.approvalDecided").value(true))
                .andExpect(jsonPath("$.data.events.invitationReceived").value(true));

        assertThat(admin().queryForObject("""
                SELECT count(*) FROM identity.user_notification_preferences WHERE identity_id = ?
                """, Integer.class, identity)).isZero();
    }

    @Test
    void patchMergesOnlyProvidedTopLevelAndNestedValues() throws Exception {
        UUID identity = identity();
        String path = "/api/v1/users/me/notification-preferences";

        mvc.perform(patch(path).header("Authorization", bearer(identity)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emailEnabled\":false,\"events\":{\"driftDetected\":false}}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.code").value("NOTIFICATION_PREFERENCES_UPDATED"))
                .andExpect(jsonPath("$.data.inAppEnabled").value(true))
                .andExpect(jsonPath("$.data.emailEnabled").value(false))
                .andExpect(jsonPath("$.data.digestFrequency").value("IMMEDIATE"))
                .andExpect(jsonPath("$.data.events.driftDetected").value(false))
                .andExpect(jsonPath("$.data.events.reviewRequested").value(true));

        mvc.perform(patch(path).header("Authorization", bearer(identity)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"inAppEnabled\":false,\"digestFrequency\":\"WEEKLY\",\"events\":{\"reviewRequested\":false}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.inAppEnabled").value(false))
                .andExpect(jsonPath("$.data.emailEnabled").value(false))
                .andExpect(jsonPath("$.data.digestFrequency").value("WEEKLY"))
                .andExpect(jsonPath("$.data.events.driftDetected").value(false))
                .andExpect(jsonPath("$.data.events.reviewRequested").value(false))
                .andExpect(jsonPath("$.data.events.approvalDecided").value(true))
                .andExpect(jsonPath("$.data.events.invitationReceived").value(true));

        mvc.perform(get(path).header("Authorization", bearer(identity)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.emailEnabled").value(false))
                .andExpect(jsonPath("$.data.digestFrequency").value("WEEKLY"))
                .andExpect(jsonPath("$.data.events.driftDetected").value(false))
                .andExpect(jsonPath("$.data.events.reviewRequested").value(false));
        assertThat(admin().queryForObject("""
                SELECT count(*) FROM identity.user_notification_preferences WHERE identity_id = ?
                """, Integer.class, identity)).isEqualTo(1);
    }

    @Test
    void rejectsEmptyNullUnknownWrongTypeAndInvalidEnumPatchValues() throws Exception {
        UUID identity = identity();
        String path = "/api/v1/users/me/notification-preferences";
        String[] invalidBodies = {
                "{}", "{\"events\":{}}", "{\"events\":null}",
                "{\"inAppEnabled\":null}", "{\"emailEnabled\":\"false\"}",
                "{\"digestFrequency\":null}", "{\"digestFrequency\":\"MONTHLY\"}",
                "{\"unknown\":true}", "{\"events\":{\"unknown\":true}}",
                "{\"events\":{\"approvalDecided\":null}}",
                "{\"events\":{\"invitationReceived\":1}}"
        };
        for (String body : invalidBodies) {
            mvc.perform(patch(path).header("Authorization", bearer(identity))
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(header().string("Cache-Control", "no-store"))
                    .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        }
        mvc.perform(patch(path).header("Authorization", bearer(identity))
                        .contentType(MediaType.TEXT_PLAIN).content("emailEnabled=false"))
                .andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_MEDIA_TYPE"));
    }

    @Test
    void authenticationLifecycleAndIdentityStatusAreEnforced() throws Exception {
        String path = "/api/v1/users/me/notification-preferences";
        mvc.perform(get(path)).andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));

        UUID revoked = identity();
        admin().update("UPDATE identity.identities SET authn_version = 2 WHERE identity_id = ?", revoked);
        mvc.perform(get(path).header("Authorization", bearer(revoked)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("ACCESS_TOKEN_REVOKED"));

        UUID disabled = identity();
        admin().update("UPDATE identity.identities SET status = 'DISABLED' WHERE identity_id = ?", disabled);
        mvc.perform(get(path).header("Authorization", bearer(disabled)))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("IDENTITY_INACTIVE"));
    }

    private UUID identity() {
        return registration.registerLocal("liv204-preferences-" + UUID.randomUUID() + "@example.test",
                "A-secure-password-123");
    }

    private String bearer(UUID identity) {
        return "Bearer " + tokens.issue(identity);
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
        Path file = Files.createTempFile("liv204-preferences-jwt-", ".pem");
        Files.writeString(file, "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encoded)
                + "\n-----END " + type + "-----\n", StandardCharsets.US_ASCII);
        file.toFile().deleteOnExit();
        return file;
    }

    private record KeyPaths(Path privatePath, Path publicPath) {}
}
