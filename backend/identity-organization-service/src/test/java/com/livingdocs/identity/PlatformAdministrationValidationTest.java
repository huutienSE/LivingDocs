package com.livingdocs.identity;

import com.livingdocs.identity.controller.PlatformAdministrationController;
import com.livingdocs.identity.dto.response.PlatformCursorPage;
import com.livingdocs.identity.exception.GlobalExceptionHandler;
import com.livingdocs.identity.service.PlatformAdministrationService;
import com.livingdocs.identity.service.PlatformAdministrationService.Actor;
import com.livingdocs.identity.service.PlatformAdministrationService.AuditQuery;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PlatformAdministrationValidationTest {
    private static final String ROOT = "/api/v1/platform/";
    private static final List<String> ROUTES = List.of("tenants", "identities", "s01/audit-events");
    private final PlatformAdministrationService service = mock(PlatformAdministrationService.class);
    private final Actor actor = new Actor(UUID.randomUUID(), 1);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        Jwt jwt = Jwt.withTokenValue("test").header("alg", "RS256")
                .subject(actor.identityId().toString()).claim("authnVersion", actor.authnVersion()).build();
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(jwt, null));
        mvc = MockMvcBuilders.standaloneSetup(new PlatformAdministrationController(service), new InvalidReturn())
                .setControllerAdvice(new GlobalExceptionHandler())
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .build();
    }

    @AfterEach
    void clearPrincipal() {
        SecurityContextHolder.clearContext();
    }

    static Stream<Arguments> invalidSizes() {
        return ROUTES.stream().flatMap(route -> Stream.of("-1", "0", "101", "102", "abc")
                .map(size -> Arguments.of(route, size)));
    }

    @ParameterizedTest(name = "{0} size={1}")
    @MethodSource("invalidSizes")
    void rejectsInvalidSizeBeforeServiceInvocation(String route, String size) throws Exception {
        mvc.perform(get(ROOT + route).param("size", size).header("X-Correlation-ID", "page-size-test"))
                .andExpect(result -> {
                    if ("abc".equals(size)) {
                        assertThat(result.getResolvedException()).isInstanceOf(MethodArgumentTypeMismatchException.class);
                    } else {
                        assertThat(result.getResolvedException()).isInstanceOfSatisfying(
                                HandlerMethodValidationException.class, ex -> assertThat(ex.isForReturnValue()).isFalse());
                    }
                })
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("X-Correlation-ID", "page-size-test"))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").value("Invalid request"))
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.detail").value("Request is invalid"))
                .andExpect(jsonPath("$.instance").value(startsWith("urn:uuid:")))
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.correlationId").value("page-size-test"))
                .andExpect(jsonPath("$.data").doesNotExist());
        verifyNoInteractions(service);
    }

    static Stream<Arguments> validSizes() {
        return ROUTES.stream().flatMap(route -> Stream.of(1, 100, null).map(size -> Arguments.of(route, size)));
    }

    @ParameterizedTest(name = "{0} size={1}")
    @MethodSource("validSizes")
    void acceptsBoundariesAndAppliesDefault(String route, Integer size) throws Exception {
        int expected = size == null ? 20 : size;
        switch (route) {
            case "tenants" -> when(service.tenants(actor, null, null, null, expected))
                    .thenReturn(new PlatformCursorPage<>(List.of(), null));
            case "identities" -> when(service.identities(actor, null, null, null, expected))
                    .thenReturn(new PlatformCursorPage<>(List.of(), null));
            case "s01/audit-events" -> when(service.audit(actor,
                    new AuditQuery(null, null, null, null, null, null, null, expected)))
                    .thenReturn(new PlatformCursorPage<>(List.of(), null));
            default -> throw new AssertionError(route);
        }
        var request = get(ROOT + route);
        if (size != null) request.param("size", size.toString());
        mvc.perform(request).andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isArray());
    }

    @Test
    void invalidResponseRemainsAServerError() throws Exception {
        mvc.perform(get("/validation-test/invalid-return"))
                .andExpect(result -> assertThat(result.getResolvedException()).isInstanceOfSatisfying(
                        HandlerMethodValidationException.class, ex -> assertThat(ex.isForReturnValue()).isTrue()))
                .andExpect(status().isInternalServerError())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"));
    }

    @RestController
    static class InvalidReturn {
        @GetMapping("/validation-test/invalid-return")
        @NotNull
        public String invalidReturn() {
            return null;
        }
    }
}
