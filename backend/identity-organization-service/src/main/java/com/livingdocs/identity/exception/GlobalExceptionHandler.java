package com.livingdocs.identity.exception;

import com.livingdocs.identity.security.RedisLoginRateLimiter.LoginSecurityUnavailableException;
import com.livingdocs.identity.security.WorkloadCredentialRegistry.InvalidWorkloadException;
import com.livingdocs.identity.security.WorkloadCredentialRegistry.RegistryUnavailableException;
import com.livingdocs.identity.service.impl.ServiceTokenServiceImpl.WorkloadScopeException;
import com.livingdocs.identity.service.RepositoryBindingClient;
import com.livingdocs.identity.service.PlatformAdministrationService.AdministrationFailure;
import com.livingdocs.identity.service.PlatformProvisioningRequestService.DecisionFailure;
import com.livingdocs.identity.service.PlatformTenantProvisioningService.ProvisioningFailure;
import com.livingdocs.identity.service.PlatformTenantProvisioningService.Reason;
import com.livingdocs.identity.service.TenantProvisioningRequestService.Conflict;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.net.URI;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Pattern SAFE_CORRELATION_ID = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    private static final MediaType PROBLEM_JSON = MediaType.parseMediaType("application/problem+json");

    @ExceptionHandler(OAuthException.class)
    public ResponseEntity<ProblemDetail> oauth(OAuthException ex, HttpServletRequest request) {
        return problem(ex.getStatus(), ex.getCode(), "OAuth rejected", ex.getMessage(), request);
    }

    @ExceptionHandler(InvalidWorkloadException.class)
    public ResponseEntity<ProblemDetail> invalidWorkload(Exception ex, HttpServletRequest request) {
        return problem(HttpStatus.UNAUTHORIZED, "INVALID_WORKLOAD_CREDENTIAL", "Unauthenticated",
                "Invalid workload credential", request);
    }

    @ExceptionHandler(org.springframework.security.oauth2.jwt.BadJwtException.class)
    public ResponseEntity<ProblemDetail> invalidAssertion(Exception ex, HttpServletRequest request) {
        return problem(HttpStatus.UNAUTHORIZED, "INVALID_SERVICE_ASSERTION", "Unauthenticated",
                "Invalid service assertion", request);
    }

    @ExceptionHandler(WorkloadScopeException.class)
    public ResponseEntity<ProblemDetail> workloadScope(Exception ex, HttpServletRequest request) {
        return problem(HttpStatus.FORBIDDEN, "WORKLOAD_SCOPE_DENIED", "Forbidden",
                "Workload scope is not authorized", request);
    }

    @ExceptionHandler({RegistryUnavailableException.class, DataAccessException.class})
    public ResponseEntity<ProblemDetail> authorityUnavailable(Exception ex, HttpServletRequest request) {
        if (ex instanceof DataAccessException && !request.getRequestURI().startsWith("/internal/v1/")) {
            return internalError(request);
        }
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "AUTHORITY_UNAVAILABLE", "Service unavailable",
                "Authority is temporarily unavailable", request);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ProblemDetail> badScope(Exception ex, HttpServletRequest request) {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid request", "Invalid action or scope", request);
    }

    @ExceptionHandler(AuthorityException.class)
    public ResponseEntity<ProblemDetail> authority(AuthorityException ex, HttpServletRequest request) {
        if ("ACCESS_TOKEN_REVOKED".equals(ex.getCode())) {
            return problem(HttpStatus.UNAUTHORIZED, ex.getCode(), "Unauthenticated", "Sign in again", request);
        }
        return problem(HttpStatus.FORBIDDEN, ex.getCode(), "Forbidden",
                "Current authority is unavailable for this identity", request);
    }

    @ExceptionHandler(RepositoryBindingClient.Unavailable.class)
    public ResponseEntity<ProblemDetail> bindingUnavailable(Exception ex, HttpServletRequest request) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "BINDING_UNAVAILABLE", "Service unavailable",
                "Repository binding authority is temporarily unavailable", request);
    }

    @ExceptionHandler(GrantConflictException.class)
    public ResponseEntity<ProblemDetail> grantConflict(Exception ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, "GRANT_CONFLICT", "Conflict", ex.getMessage(), request);
    }

    @ExceptionHandler(Conflict.class)
    public ResponseEntity<ProblemDetail> provisioningRequestConflict(Conflict ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, ex.code(), "Conflict", ex.getMessage(), request);
    }

    @ExceptionHandler(DecisionFailure.class)
    public ResponseEntity<ProblemDetail> platformDecision(DecisionFailure ex, HttpServletRequest request) {
        String title = ex.getStatus() == HttpStatus.NOT_FOUND ? "Not found" : "Conflict";
        return problem(ex.getStatus(), ex.getCode(), title, ex.getMessage(), request);
    }

    @ExceptionHandler(ProvisioningFailure.class)
    public ResponseEntity<ProblemDetail> tenantProvisioning(ProvisioningFailure ex, HttpServletRequest request) {
        boolean missing = ex.getReason() == Reason.NOT_FOUND;
        return problem(missing ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT, ex.getReason().getCode(),
                missing ? "Not found" : "Conflict", ex.getMessage(), request);
    }

    @ExceptionHandler(AdministrationFailure.class)
    public ResponseEntity<ProblemDetail> platformAdministration(AdministrationFailure ex, HttpServletRequest request) {
        HttpStatus status = switch (ex.getReason()) {
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case TOKEN_REVOKED -> HttpStatus.UNAUTHORIZED;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.CONFLICT;
        };
        return problem(status, ex.getReason().getCode(), status.getReasonPhrase(), ex.getMessage(), request);
    }

    @ExceptionHandler(AdminConflictException.class)
    public ResponseEntity<ProblemDetail> adminConflict(Exception ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, "ADMIN_CONFLICT", "Conflict",
                "The administration action conflicts with current authority", request);
    }

    @ExceptionHandler(AdminPreconditionException.class)
    public ResponseEntity<ProblemDetail> adminPrecondition(Exception ex, HttpServletRequest request) {
        return problem(HttpStatus.PRECONDITION_FAILED, "ROLE_SET_CHANGED", "Precondition failed",
                "The workspace role set changed; reload it and retry", request);
    }

    @ExceptionHandler(InvalidCredentialsException.class)
    public ResponseEntity<ProblemDetail> invalidCredentials(InvalidCredentialsException ex, HttpServletRequest request) {
        return problem(HttpStatus.UNAUTHORIZED, InvalidCredentialsException.CODE,
                "Invalid credentials", "Invalid email or password", request);
    }

    @ExceptionHandler(LoginRateLimitedException.class)
    public ResponseEntity<ProblemDetail> loginRateLimited(LoginRateLimitedException ex, HttpServletRequest request) {
        ResponseEntity<ProblemDetail> response = problem(HttpStatus.TOO_MANY_REQUESTS,
                LoginRateLimitedException.CODE, "Too many requests", "Too many login attempts", request);
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .headers(response.getHeaders())
                .header("Cache-Control", "no-store")
                .header("Retry-After", Long.toString(ex.getRetryAfterSeconds()))
                .body(response.getBody());
    }

    @ExceptionHandler(LoginSecurityUnavailableException.class)
    public ResponseEntity<ProblemDetail> loginSecurityUnavailable(LoginSecurityUnavailableException ex, HttpServletRequest request) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "LOGIN_SECURITY_UNAVAILABLE",
                "Service unavailable", "Login is temporarily unavailable", request);
    }

    @ExceptionHandler(SessionException.class)
    public ResponseEntity<ProblemDetail> session(SessionException ex, HttpServletRequest request) {
        ResponseEntity<ProblemDetail> response = problem(ex.getStatus(), ex.getCode(),
                ex.getStatus().getReasonPhrase(), ex.getMessage(), request);
        if (ex.getRetryAfterSeconds() > 0) {
            return ResponseEntity.status(ex.getStatus()).headers(response.getHeaders())
                    .header("Retry-After", Long.toString(ex.getRetryAfterSeconds())).body(response.getBody());
        }
        return response;
    }

    @ExceptionHandler(IdentityAlreadyExistsException.class)
    public ResponseEntity<ProblemDetail> duplicateIdentity(
            IdentityAlreadyExistsException ex, HttpServletRequest request) {
        return problem(HttpStatus.CONFLICT, IdentityAlreadyExistsException.CODE,
                "Identity already exists", "An identity already exists for this email", request);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ProblemDetail> methodValidation(HandlerMethodValidationException ex,
                                                         HttpServletRequest request) {
        if (ex.isForReturnValue()) {
            return internalError(request);
        }
        return invalidRequest(ex, request);
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, ConstraintViolationException.class,
            HttpMessageNotReadableException.class, MissingRequestHeaderException.class,
            MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ProblemDetail> invalidRequest(Exception ex, HttpServletRequest request) {
        String detail = "/api/v1/auth/login".equals(request.getRequestURI())
                ? "Login request is invalid" : request.getRequestURI().startsWith("/internal/v1/")
                ? "Internal request is invalid" : "/api/v1/auth/register".equals(request.getRequestURI())
                ? "Registration request is invalid" : "Request is invalid";
        return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Invalid request", detail, request);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ProblemDetail> unsupportedMedia(
            HttpMediaTypeNotSupportedException ex, HttpServletRequest request) {
        return problem(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE",
                "Unsupported media type", "Content-Type must be application/json", request);
    }

    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    public ResponseEntity<ProblemDetail> missingRoute(Exception ex, HttpServletRequest request) {
        return problem(HttpStatus.NOT_FOUND, "NOT_FOUND",
                "Not found", "The requested resource was not found", request);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ProblemDetail> persistenceFailure(
            DataIntegrityViolationException ex, HttpServletRequest request) {
        return internalError(request);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ProblemDetail> unexpected(Exception ex, HttpServletRequest request) {
        return internalError(request);
    }

    private ResponseEntity<ProblemDetail> internalError(HttpServletRequest request) {
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "Internal error", "The request could not be completed", request);
    }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String title, String detail, HttpServletRequest request) {
        ProblemDetail body = ProblemDetail.forStatusAndDetail(status, detail);
        body.setType(URI.create("about:blank"));
        body.setTitle(title);
        body.setInstance(URI.create("urn:uuid:" + UUID.randomUUID()));
        body.setProperty("code", code);

        String correlationId = correlationId(request);
        body.setProperty("correlationId", correlationId);

        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status).contentType(PROBLEM_JSON)
                .header("X-Correlation-ID", correlationId);
        if (request.getRequestURI().startsWith("/api/v1/auth/")
                || request.getRequestURI().startsWith("/internal/v1/")
                || request.getRequestURI().startsWith("/api/v1/users/me")
                || request.getRequestURI().startsWith("/api/v1/tenant-provisioning-requests")
                || request.getRequestURI().startsWith("/api/v1/platform/tenant-provisioning-requests")
                || request.getRequestURI().startsWith("/api/v1/platform/")) {
            builder.header("Cache-Control", "no-store");
        }
        return builder.body(body);
    }

    public static String correlationId(HttpServletRequest request) {
        String attribute = GlobalExceptionHandler.class.getName() + ".correlationId";
        if (request.getAttribute(attribute) instanceof String saved) return saved;
        String incoming = request.getHeader("X-Correlation-ID");
        String id = incoming != null && SAFE_CORRELATION_ID.matcher(incoming).matches()
                ? incoming : UUID.randomUUID().toString();
        request.setAttribute(attribute, id);
        return id;
    }
}
