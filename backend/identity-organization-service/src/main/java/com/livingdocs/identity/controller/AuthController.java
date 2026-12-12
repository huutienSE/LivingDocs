package com.livingdocs.identity.controller;

import com.livingdocs.identity.dto.request.RegisterRequest;
import com.livingdocs.identity.dto.request.LoginRequest;
import com.livingdocs.identity.dto.response.LoginResponse;
import com.livingdocs.identity.dto.response.ProblemResponse;
import com.livingdocs.identity.dto.response.RegisterResponse;
import com.livingdocs.identity.dto.response.SuccessResponse;
import com.livingdocs.identity.model.SuccessCode;
import com.livingdocs.identity.service.RegistrationService;
import com.livingdocs.identity.service.LoginService;
import com.livingdocs.identity.service.SessionLifecycleService;
import com.livingdocs.identity.security.JwtTokenIssuer;
import com.livingdocs.identity.security.SessionCookieFactory;
import com.livingdocs.identity.security.SessionRequestGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final RegistrationService registrationService;
    private final LoginService loginService;
    private final JwtTokenIssuer tokens;
    private final SessionLifecycleService sessions;
    private final SessionCookieFactory cookies;
    private final SessionRequestGuard requestGuard;

    @PostMapping(value = "/login", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api002_post", summary = "Log in with local credential and issue User JWT",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = LoginRequest.class),
                            examples = @ExampleObject(value = """
                                    {"email":"person@example.com","password":"A-secure-password-123"}
                                    """))))
    // khai báo api documentation với swagger
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Access token issued", useReturnTypeSchema = true,
                    headers = {
                            @Header(name = "Cache-Control", schema = @Schema(allowableValues = "no-store")),
                            @Header(name = "Set-Cookie", description = "Browser Origin only; ld_refresh and ld_csrf")
                    }, content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            {"code":"LOGIN_SUCCEEDED","message":"Login completed","data":{"accessToken":"eyJ...redacted","tokenType":"Bearer","expiresIn":900}}
                            """))),
            // bad req
            @ApiResponse(responseCode = "400", description = "Invalid request",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = @ExampleObject(value = """
                                    {"type":"about:blank","title":"Invalid request","status":400,"detail":"Login request is invalid","instance":"urn:uuid:40000000-0000-4000-8000-000000000002","code":"INVALID_REQUEST","correlationId":"example-correlation-400"}
                                    """))),
            // unauthorized
            @ApiResponse(responseCode = "401", description = "Invalid credentials",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = @ExampleObject(value = """
                                    {"type":"about:blank","title":"Invalid credentials","status":401,"detail":"Invalid email or password","instance":"urn:uuid:40000000-0000-4000-8000-000000000003","code":"INVALID_CREDENTIALS","correlationId":"example-correlation-401"}
                                    """))),
            @ApiResponse(responseCode = "403", description = "Origin denied",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = @ExampleObject(value = """
                                    {"type":"about:blank","title":"Forbidden","status":403,"detail":"Session request is forbidden","instance":"urn:uuid:40000000-0000-4000-8000-000000000008","code":"SESSION_ORIGIN_DENIED","correlationId":"example-correlation-403"}
                                    """))),
            @ApiResponse(responseCode = "415", description = "Content-Type must be application/json",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = @ExampleObject(value = """
                                    {"type":"about:blank","title":"Unsupported media type","status":415,"detail":"Content-Type must be application/json","instance":"urn:uuid:40000000-0000-4000-8000-000000000004","code":"UNSUPPORTED_MEDIA_TYPE","correlationId":"example-correlation-415"}
                                    """))),
            // to many requests
            @ApiResponse(responseCode = "429", description = "Login rate limited",
                    headers = {
                            @Header(name = "Cache-Control", schema = @Schema(allowableValues = "no-store")),
                            @Header(name = "Retry-After", description = "Seconds until retry", schema = @Schema(type = "string"))
                    },
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = @ExampleObject(value = """
                                    {"type":"about:blank","title":"Too many requests","status":429,"detail":"Too many login attempts","instance":"urn:uuid:40000000-0000-4000-8000-000000000005","code":"LOGIN_RATE_LIMITED","correlationId":"example-correlation-429"}
                                    """))),
            // service unavailable
            @ApiResponse(responseCode = "503", description = "Login security unavailable",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = @ExampleObject(value = """
                                    {"type":"about:blank","title":"Service unavailable","status":503,"detail":"Login is temporarily unavailable","instance":"urn:uuid:40000000-0000-4000-8000-000000000006","code":"LOGIN_SECURITY_UNAVAILABLE","correlationId":"example-correlation-503"}
                                    """))),
            @ApiResponse(responseCode = "500", description = "Internal error",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = @ExampleObject(value = """
                                    {"type":"about:blank","title":"Internal error","status":500,"detail":"The request could not be completed","instance":"urn:uuid:40000000-0000-4000-8000-000000000007","code":"INTERNAL_ERROR","correlationId":"example-correlation-500"}
                                    """)))
    })

    // @RequestBody tự động chuyển JSON sang obj LoginRequest
    // @Valid kích hoạt các annnotation được định nghĩa bên trong class LoginReuest
    public ResponseEntity<SuccessResponse<LoginResponse>> login(@Valid @RequestBody LoginRequest request,
            @RequestHeader(value = "Origin", required = false) String origin) {
        boolean browser = requestGuard.browserLogin(origin);
        var authenticated = loginService.verifyCredentials(request.getEmail(), request.getPassword());
        String token = tokens.issue(authenticated.identityId(), authenticated.authnVersion());
        ResponseEntity.BodyBuilder response = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (browser) {
            for (String cookie : cookies.issued(sessions.create(authenticated.identityId(), authenticated.authnVersion()))) {
                response.header("Set-Cookie", cookie);
            }
        }
        return response
                .body(SuccessResponse.of(SuccessCode.LOGIN_SUCCEEDED, new LoginResponse(token, JwtTokenIssuer.EXPIRES_IN_SECONDS)));
    }

    @PostMapping(value = "/refresh", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api004_post", summary = "Rotate browser refresh session and issue User JWT",
            security = @SecurityRequirement(name = "refreshCookie"))
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Session rotated", useReturnTypeSchema = true,
                    headers = {
                            @Header(name = "Set-Cookie"),
                            @Header(name = "Cache-Control", schema = @Schema(allowableValues = "no-store"))
                    }, content = @Content(mediaType = "application/json", examples = @ExampleObject(value = """
                            {"code":"SESSION_REFRESHED","message":"Session refreshed","data":{"accessToken":"eyJ...redacted","tokenType":"Bearer","expiresIn":900}}
                            """))),
            @ApiResponse(responseCode = "401", description = "Session invalid or replayed",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = {
                                    @ExampleObject(name = "invalid", value = """
                                            {"type":"about:blank","title":"Unauthorized","status":401,"detail":"Session is unavailable","instance":"urn:uuid:40000000-0000-4000-8000-000000000011","code":"SESSION_INVALID","correlationId":"example-correlation-401"}
                                            """),
                                    @ExampleObject(name = "replay", value = """
                                            {"type":"about:blank","title":"Unauthorized","status":401,"detail":"Session is unavailable","instance":"urn:uuid:40000000-0000-4000-8000-000000000012","code":"SESSION_REPLAYED","correlationId":"example-correlation-401"}
                                            """)
                            })),
            @ApiResponse(responseCode = "403", description = "Origin or CSRF denied",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = {
                                    @ExampleObject(name = "csrf", value = """
                                            {"type":"about:blank","title":"Forbidden","status":403,"detail":"Session request is forbidden","instance":"urn:uuid:40000000-0000-4000-8000-000000000013","code":"SESSION_CSRF_INVALID","correlationId":"example-correlation-403"}
                                            """),
                                    @ExampleObject(name = "origin", value = """
                                            {"type":"about:blank","title":"Forbidden","status":403,"detail":"Session request is forbidden","instance":"urn:uuid:40000000-0000-4000-8000-000000000014","code":"SESSION_ORIGIN_DENIED","correlationId":"example-correlation-403"}
                                            """)
                            })),
            @ApiResponse(responseCode = "429", description = "Refresh rate limited",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = @ExampleObject(value = """
                                    {"type":"about:blank","title":"Too Many Requests","status":429,"detail":"Too many refresh attempts","instance":"urn:uuid:40000000-0000-4000-8000-000000000015","code":"SESSION_RATE_LIMITED","correlationId":"example-correlation-429"}
                                    """))),
            @ApiResponse(responseCode = "503", description = "Session security unavailable",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = @ExampleObject(value = """
                                    {"type":"about:blank","title":"Service Unavailable","status":503,"detail":"Session security is temporarily unavailable","instance":"urn:uuid:40000000-0000-4000-8000-000000000016","code":"SESSION_SECURITY_UNAVAILABLE","correlationId":"example-correlation-503"}
                                    """))),
            @ApiResponse(responseCode = "500", description = "Internal error",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = @ExampleObject(value = """
                                    {"type":"about:blank","title":"Internal error","status":500,"detail":"The request could not be completed","instance":"urn:uuid:40000000-0000-4000-8000-000000000017","code":"INTERNAL_ERROR","correlationId":"example-correlation-500"}
                                    """)))
    })
    public ResponseEntity<SuccessResponse<LoginResponse>> refresh(
            @CookieValue(value = "ld_refresh", required = false) String refreshToken,
            @CookieValue(value = "ld_csrf", required = false) String csrfCookie,
            @RequestHeader(value = "X-CSRF-Token", required = false) String csrfHeader,
            @RequestHeader(value = "Origin", required = false) String origin) {
        requestGuard.requireOrigin(origin);
        requestGuard.requireCsrf(csrfCookie, csrfHeader);
        var refreshed = sessions.refresh(refreshToken, csrfHeader);
        String access = tokens.issue(refreshed.identityId(), refreshed.authnVersion());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("Set-Cookie", cookies.rotated(refreshed))
                .body(SuccessResponse.of(SuccessCode.SESSION_REFRESHED,
                        new LoginResponse(access, JwtTokenIssuer.EXPIRES_IN_SECONDS)));
    }

    @PostMapping("/logout")
    @Operation(operationId = "api003_post", summary = "Revoke the current browser refresh session",
            security = @SecurityRequirement(name = "refreshCookie"))
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Current session ended",
                    headers = {
                            @Header(name = "Set-Cookie", description = "Expires ld_refresh and ld_csrf"),
                            @Header(name = "Cache-Control", schema = @Schema(allowableValues = "no-store"))
                    }),
            @ApiResponse(responseCode = "401", description = "Session invalid",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = @ExampleObject(value = """
                                    {"type":"about:blank","title":"Unauthorized","status":401,"detail":"Session is unavailable","instance":"urn:uuid:40000000-0000-4000-8000-000000000018","code":"SESSION_INVALID","correlationId":"example-correlation-401"}
                                    """))),
            @ApiResponse(responseCode = "403", description = "Origin or CSRF denied",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = {
                                    @ExampleObject(name = "csrf", value = """
                                            {"type":"about:blank","title":"Forbidden","status":403,"detail":"Session request is forbidden","instance":"urn:uuid:40000000-0000-4000-8000-000000000019","code":"SESSION_CSRF_INVALID","correlationId":"example-correlation-403"}
                                            """),
                                    @ExampleObject(name = "origin", value = """
                                            {"type":"about:blank","title":"Forbidden","status":403,"detail":"Session request is forbidden","instance":"urn:uuid:40000000-0000-4000-8000-000000000020","code":"SESSION_ORIGIN_DENIED","correlationId":"example-correlation-403"}
                                            """)
                            })),
            @ApiResponse(responseCode = "500", description = "Internal error",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class),
                            examples = @ExampleObject(value = """
                                    {"type":"about:blank","title":"Internal error","status":500,"detail":"The request could not be completed","instance":"urn:uuid:40000000-0000-4000-8000-000000000021","code":"INTERNAL_ERROR","correlationId":"example-correlation-500"}
                                    """)))
    })
    public ResponseEntity<Void> logout(
            @CookieValue(value = "ld_refresh", required = false) String refreshToken,
            @CookieValue(value = "ld_csrf", required = false) String csrfCookie,
            @RequestHeader(value = "X-CSRF-Token", required = false) String csrfHeader,
            @RequestHeader(value = "Origin", required = false) String origin) {
        requestGuard.requireOrigin(origin);
        requestGuard.requireCsrf(csrfCookie, csrfHeader);
        sessions.logout(refreshToken, csrfHeader);
        ResponseEntity.HeadersBuilder<?> response = ResponseEntity.noContent().cacheControl(CacheControl.noStore());
        for (String cookie : cookies.cleared()) response.header("Set-Cookie", cookie);
        return response.build();
    }

    @PostMapping(value = "/register", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api001_post", summary = "Register a local Identity without tenant or role")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Identity created. data.identityId is the new identity UUID.",
                    useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "Invalid request",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class))),
            @ApiResponse(responseCode = "409", description = "Identity already exists",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class))),
            @ApiResponse(responseCode = "415", description = "Unsupported media type",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class))),
            @ApiResponse(responseCode = "500", description = "Internal error",
                    content = @Content(mediaType = "application/problem+json", schema = @Schema(implementation = ProblemResponse.class)))
    })
    public ResponseEntity<SuccessResponse<RegisterResponse>> register(@Valid @RequestBody RegisterRequest request) {
        UUID identityId = registrationService.registerLocal(request.getEmail(), request.getPassword());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(SuccessResponse.of(SuccessCode.IDENTITY_REGISTERED, new RegisterResponse(identityId)));
    }
}
