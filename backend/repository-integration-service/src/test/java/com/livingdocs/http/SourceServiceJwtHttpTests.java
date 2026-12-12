package com.livingdocs.http;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.livingdocs.config.SourceSecurityConfiguration;
import com.livingdocs.config.SourceServiceJwtConfiguration;
import com.livingdocs.controller.RepositoryBindingController;
import com.livingdocs.controller.SourceController;
import com.livingdocs.exception.SourceProblems;
import com.livingdocs.mapper.RepositoryBindingMapperImpl;
import com.livingdocs.mapper.SourceHttpMapperImpl;
import com.livingdocs.model.RepositoryBindingEvidence;
import com.livingdocs.model.SourceResolveResult;
import com.livingdocs.model.SourceScope;
import com.livingdocs.model.SourceValidationResult;
import com.livingdocs.model.TargetKind;
import com.livingdocs.model.ValidationReason;
import com.livingdocs.model.ValidationStatus;
import com.livingdocs.security.S01SourceServiceIdentityMapper;
import com.livingdocs.service.RepositoryBindingService;
import com.livingdocs.service.SourceResolveService;
import com.livingdocs.service.SourceContentService;
import com.livingdocs.service.SourceValidationService;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@WebMvcTest({SourceController.class, RepositoryBindingController.class})
@Import({SourceSecurityConfiguration.class, SourceServiceJwtConfiguration.class, S01SourceServiceIdentityMapper.class,
        SourceProblems.class, SourceHttpMapperImpl.class, RepositoryBindingMapperImpl.class,
        SourceServiceJwtHttpTests.SecuritySetup.class})
class SourceServiceJwtHttpTests {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class SecuritySetup {}

    private static final String RESOLVE = "/internal/v1/source/resolve";
    private static final String VALIDATE = "/internal/v1/source/validate";
    private static final String CONTENT = "/internal/v1/source/content";
    private static final String BINDING_VERIFY = "/internal/v1/repository-bindings/verify";
    private static final String ISSUER = "urn:livingdocs:s01";
    private static final String AUDIENCE = "livingdocs-s02-internal";
    private static final String SHA = "a".repeat(40);
    private static final String REF = "refs/heads/main";
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID WORKSPACE = UUID.randomUUID();
    private static final UUID REPOSITORY = UUID.randomUUID();
    private static final RSAKey KEY = signingKey();
    private static final HttpServer JWKS = startJwks();

    @Autowired private MockMvc mvc;
    @MockitoBean private SourceResolveService resolver;
    @MockitoBean private SourceContentService content;
    @MockitoBean private SourceValidationService validator;
    @MockitoBean private RepositoryBindingService bindings;

    @DynamicPropertySource
    static void trust(DynamicPropertyRegistry properties) {
        properties.add("livingdocs.source.http.allow-insecure-transport", () -> "true");
        properties.add("livingdocs.source.security.service-jwks-uri",
                () -> "http://127.0.0.1:" + JWKS.getAddress().getPort() + "/.well-known/jwks.json");
    }

    @AfterAll
    static void stopJwks() {
        JWKS.stop(0);
    }

    @ParameterizedTest
    @ValueSource(strings = {"workload:s03", "workload:s04"})
    void canResolveItsBoundRepository(String workload) throws Exception {
        var scope = new SourceScope(TENANT, WORKSPACE);
        when(resolver.resolve(eq(scope), any())).thenReturn(new SourceResolveResult(
                scope, REPOSITORY, TargetKind.BRANCH, REF, ValidationReason.CURRENT, SHA, "v1:1:1", "1",
                1L, "123456", null, null));

        request(RESOLVE, token(workload, "source:resolve", RESOLVE, claims -> {}), REPOSITORY)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SOURCE_RESOLVED"))
                .andExpect(jsonPath("$.data.tenantId").value(TENANT.toString()))
                .andExpect(jsonPath("$.data.workspaceId").value(WORKSPACE.toString()))
                .andExpect(jsonPath("$.data.repositoryConnectionId").value(REPOSITORY.toString()))
                .andExpect(jsonPath("$.data.targetKind").value("TRACKED_BRANCH"))
                .andExpect(jsonPath("$.data.targetRef").value(REF))
                .andExpect(jsonPath("$.data.resolvedSha").value(SHA))
                .andExpect(jsonPath("$.data.configRevision").value("v1:1:1"));
        verify(resolver).resolve(argThat(actual -> Long.valueOf(1).equals(actual.bindingRevision())), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "zero", "string", "fraction"})
    void sourceOperationsRequireTheIssuedPositiveBindingRevision(String invalid) throws Exception {
        var scope = new SourceScope(TENANT, WORKSPACE);
        when(resolver.resolve(eq(scope), any())).thenReturn(new SourceResolveResult(
                scope, REPOSITORY, TargetKind.BRANCH, REF, ValidationReason.CURRENT, SHA, "v1:1:1", "1",
                1L, "123456", null, null));
        String bearer = token("workload:s03", "source:resolve", RESOLVE, claims -> {
            switch (invalid) {
                case "missing" -> claims.claim("binding_revision", null);
                case "zero" -> claims.claim("binding_revision", 0L);
                case "string" -> claims.claim("binding_revision", "1");
                case "fraction" -> claims.claim("binding_revision", 1.5);
                default -> throw new IllegalArgumentException(invalid);
            }
        });
        request(RESOLVE, bearer, REPOSITORY).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_SERVICE_IDENTITY"));
        verifyNoInteractions(resolver, validator, content, bindings);
    }

    @Test
    void s04ReceivesEvidenceForTheCurrentBoundHead() throws Exception {
        Instant now = Instant.now();
        var scope = new SourceScope(TENANT, WORKSPACE);
        when(validator.validate(eq(scope), any())).thenReturn(new SourceValidationResult(
                UUID.randomUUID(), TENANT, WORKSPACE, REPOSITORY, TargetKind.BRANCH, REF, SHA, "v1:1:1",
                ValidationStatus.PASS, ValidationReason.CURRENT, SHA, "1", now, now.plusSeconds(30)));

        request(VALIDATE, token("workload:s04", "source:validate", VALIDATE, claims -> {}), REPOSITORY)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SOURCE_VALIDATED"))
                .andExpect(jsonPath("$.data.validationStatus").value("PASS"))
                .andExpect(jsonPath("$.data.reason").value("CURRENT"))
                .andExpect(jsonPath("$.data.validatedHeadSha").value(SHA));
    }

    @Test
    void s04ValidateTokenCannotBeUsedToResolveOrReadAnotherConnection() throws Exception {
        String bearer = token("workload:s04", "source:validate", VALIDATE, claims -> {});
        request(RESOLVE, bearer, REPOSITORY).andExpect(status().isForbidden());
        request(VALIDATE, bearer, UUID.randomUUID()).andExpect(status().isForbidden());
        verifyNoInteractions(resolver, validator);
    }

    @ParameterizedTest
    @ValueSource(strings = {"workload:s03", "workload:s04"})
    void resolveTokenCannotAccessOtherOperationsOrAnotherConnection(String workload) throws Exception {
        String bearer = token(workload, "source:resolve", RESOLVE, claims -> {});
        request(VALIDATE, bearer, REPOSITORY).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        bindingRequest(bearer, TENANT, WORKSPACE, REPOSITORY).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        request(RESOLVE, bearer, UUID.randomUUID()).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        verifyNoInteractions(resolver, validator, bindings);
    }

    @ParameterizedTest
    @ValueSource(strings = {"audience", "issuer", "token-use", "workload", "path", "method", "workspace", "expiry"})
    void rejectsCredentialsOutsideTheS01Contract(String invalid) throws Exception {
        String bearer = token("workload:s03", "source:resolve", RESOLVE, claims -> {
            switch (invalid) {
                case "audience" -> claims.audience("livingdocs-s01-internal");
                case "issuer" -> claims.issuer("urn:other");
                case "token-use" -> claims.claim("token_use", "user");
                case "workload" -> claims.subject("workload:s02");
                case "path" -> claims.claim("http_path", VALIDATE);
                case "method" -> claims.claim("http_method", "GET");
                case "workspace" -> claims.claim("workspace_id", "1-1-1-1-1");
                case "expiry" -> claims.expirationTime(Date.from(Instant.now().minusSeconds(1)));
                default -> throw new IllegalArgumentException(invalid);
            }
        });
        request(RESOLVE, bearer, REPOSITORY).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_SERVICE_IDENTITY"));
        verifyNoInteractions(resolver, validator, bindings);
    }

    @Test
    void s01CanVerifyRepositoryBindingThroughHttpSecurity() throws Exception {
        var scope = new SourceScope(TENANT, WORKSPACE);
        when(bindings.verify(eq(scope), eq(REPOSITORY)))
                .thenReturn(new RepositoryBindingEvidence(TENANT, WORKSPACE, REPOSITORY, "ACTIVE", 7L, Instant.now()));

        String bearer = token("workload:s01", "repository-binding:verify", BINDING_VERIFY, claims -> {});
        bindingRequest(bearer, TENANT, WORKSPACE, REPOSITORY)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("REPOSITORY_BINDING_VERIFIED"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.bindingRevision").value(7));
    }

    @Test
    void s01BindingTokenCannotAccessSourceResolveOrValidateOrWrongScope() throws Exception {
        String s01Token = token("workload:s01", "repository-binding:verify", BINDING_VERIFY, claims -> {});
        request(RESOLVE, s01Token, REPOSITORY).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        request(VALIDATE, s01Token, REPOSITORY).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));

        String s03Token = token("workload:s03", "source:resolve", RESOLVE, claims -> {});
        bindingRequest(s03Token, TENANT, WORKSPACE, REPOSITORY).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));

        bindingRequest(s01Token, UUID.randomUUID(), WORKSPACE, REPOSITORY).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        bindingRequest(s01Token, TENANT, UUID.randomUUID(), REPOSITORY).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        bindingRequest(s01Token, TENANT, WORKSPACE, UUID.randomUUID()).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        verifyNoInteractions(resolver, validator, bindings);
    }

    @Test
    void s04CanInspectPathsThroughContentApiButCannotReadManifestOrFile() throws Exception {
        var scope = new SourceScope(TENANT, WORKSPACE);
        String blob = "b".repeat(40);
        when(content.read(eq(scope), any())).thenReturn(new SourceContentService.Result(
                REPOSITORY, TargetKind.BRANCH, REF, SHA, "100", "v1:1:1", null, null, null, 1L,
                "COMPLETE", 0, 1, 1, false, "0".repeat(64), java.util.List.of(), null, null,
                java.util.List.of(new SourceContentService.InspectedPath("src/App.java", "AVAILABLE", blob, 42L))));

        String s04Token = token("workload:s04", "source:content", CONTENT, claims -> {});
        mvc.perform(post(CONTENT).servletPath(CONTENT)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + s04Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"repositoryConnectionId":"%s","targetKind":"TRACKED_BRANCH","targetRef":"%s","headSha":"%s","mode":"INSPECT_PATHS","paths":["src/App.java"]}
                                """.formatted(REPOSITORY, REF, SHA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SOURCE_CONTENT_READ"))
                .andExpect(jsonPath("$.data.completeness").value("COMPLETE"))
                .andExpect(jsonPath("$.data.inspectedPaths[0].path").value("src/App.java"))
                .andExpect(jsonPath("$.data.inspectedPaths[0].availability").value("AVAILABLE"))
                .andExpect(jsonPath("$.data.inspectedPaths[0].blobSha").value(blob));

        String base = "b".repeat(40);
        String fp = "a".repeat(64);
        mvc.perform(post(CONTENT).servletPath(CONTENT)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + s04Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"repositoryConnectionId":"%s","targetKind":"TRACKED_BRANCH","targetRef":"%s","headSha":"%s","baseSha":"%s","targetGeneration":1,"configRevision":"v1:1:1","snapshotFingerprint":"%s","mode":"MANIFEST","page":0,"size":50}
                                """.formatted(REPOSITORY, REF, SHA, base, fp)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));

        mvc.perform(post(CONTENT).servletPath(CONTENT)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + s04Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"repositoryConnectionId":"%s","targetKind":"TRACKED_BRANCH","targetRef":"%s","headSha":"%s","baseSha":"%s","targetGeneration":1,"configRevision":"v1:1:1","snapshotFingerprint":"%s","mode":"FILE","afterPath":"src/App.java","afterBlobSha":"%s"}
                                """.formatted(REPOSITORY, REF, SHA, base, fp, blob)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));

        String s03Token = token("workload:s03", "source:content", CONTENT, claims -> {});
        mvc.perform(post(CONTENT).servletPath(CONTENT)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + s03Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"repositoryConnectionId":"%s","targetKind":"TRACKED_BRANCH","targetRef":"%s","headSha":"%s","baseSha":"%s","targetGeneration":1,"configRevision":"v1:1:1","snapshotFingerprint":"%s","mode":"MANIFEST","page":0,"size":50}
                                """.formatted(REPOSITORY, REF, SHA, base, fp)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("SOURCE_CONTENT_READ"));
    }

    private ResultActions bindingRequest(String bearer, UUID tenant, UUID workspace, UUID connection) throws Exception {
        return mvc.perform(post(BINDING_VERIFY).servletPath(BINDING_VERIFY)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"tenantId":"%s","workspaceId":"%s","repositoryConnectionId":"%s"}
                        """.formatted(tenant, workspace, connection)));
    }

    private ResultActions request(String path, String bearer, UUID connection) throws Exception {
        String binding = VALIDATE.equals(path) ? ",\"boundHeadSha\":\"" + SHA + "\",\"configRevision\":\"v1:1:1\"" : "";
        return mvc.perform(post(path).servletPath(path)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"repositoryConnectionId":"%s","targetKind":"TRACKED_BRANCH","targetRef":"%s"%s}
                        """.formatted(connection, REF, binding)));
    }

    private static String token(String workload, String operation, String path, Consumer<JWTClaimsSet.Builder> customize)
            throws Exception {
        Instant now = Instant.now();
        var claims = new JWTClaimsSet.Builder().issuer(ISSUER).audience(AUDIENCE).subject(workload)
                .issueTime(Date.from(now)).notBeforeTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(60)))
                .jwtID(UUID.randomUUID().toString()).claim("token_use", "service").claim("operation", operation)
                .claim("http_method", "POST").claim("http_path", path).claim("tenant_id", TENANT.toString())
                .claim("workspace_id", WORKSPACE.toString()).claim("repository_connection_id", REPOSITORY.toString());
        if (operation.startsWith("source:")) claims.claim("binding_revision", 1L);
        customize.accept(claims);
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(KEY.getKeyID()).build(), claims.build());
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }

    private static RSAKey signingKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("s01-fixture-key").generate();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static HttpServer startJwks() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            byte[] publicKeys = new JWKSet(KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            server.createContext("/.well-known/jwks.json", exchange -> {
                try (exchange) {
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, publicKeys.length);
                    exchange.getResponseBody().write(publicKeys);
                }
            });
            server.start();
            return server;
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }
}
