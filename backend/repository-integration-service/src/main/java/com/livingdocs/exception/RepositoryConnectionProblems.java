package com.livingdocs.exception;

import com.livingdocs.controller.RepositoryConnectionController;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.security.SourceCorrelationFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.Locale;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.databind.json.JsonMapper;

/** RFC 9457 application/problem+json writer and MVC advice for API-047 (D09). */
@RestControllerAdvice(assignableTypes = {
        RepositoryConnectionController.class,
        com.livingdocs.controller.RepositorySourceBrowserController.class,
        com.livingdocs.controller.TrackedBranchController.class,
        com.livingdocs.controller.WebhookDeliveryController.class
})
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class RepositoryConnectionProblems {

    private final JsonMapper json;

    public ProblemDetail body(RepositoryConnectionError error, HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.valueOf(error.getStatus()), error.getDetail());
        problem.setType(URI.create("urn:livingdocs:problem:" + error.name().toLowerCase(Locale.ROOT).replace('_', '-')));
        problem.setTitle(HttpStatus.valueOf(error.getStatus()).getReasonPhrase());
        problem.setInstance(URI.create("urn:uuid:" + UUID.randomUUID()));
        problem.setProperty("code", error.name());
        problem.setProperty("correlationId", request.getAttribute(SourceCorrelationFilter.ATTRIBUTE));
        return problem;
    }

    public void write(RepositoryConnectionError error, HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setStatus(error.getStatus());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        if (error == RepositoryConnectionError.UNAUTHENTICATED) {
            response.setHeader("WWW-Authenticate", "Bearer");
        }
        if (error == RepositoryConnectionError.METHOD_NOT_ALLOWED) {
            response.setHeader("Allow", allowHeader(request));
        }
        json.writeValue(response.getOutputStream(), body(error, request));
    }

    @ExceptionHandler(RepositoryConnectionException.class)
    ResponseEntity<ProblemDetail> rejection(RepositoryConnectionException ex, HttpServletRequest request) {
        return toResponse(ex.getError(), request);
    }

    @ExceptionHandler(GitHubAuthorizationException.class)
    ResponseEntity<ProblemDetail> authorizationRejection(GitHubAuthorizationException ex, HttpServletRequest request) {
        return toResponse(RepositoryConnectionError.fromAuthorizationError(ex.getError()), request);
    }

    @ExceptionHandler({
            MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class,
            ServletRequestBindingException.class
    })
    ResponseEntity<ProblemDetail> invalidRequest(HttpServletRequest request) {
        return toResponse(RepositoryConnectionError.INVALID_REQUEST, request);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ProblemDetail> methodNotAllowed(HttpServletRequest request) {
        return toResponse(RepositoryConnectionError.METHOD_NOT_ALLOWED, request);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ProblemDetail> unsupportedMediaType(HttpServletRequest request) {
        return toResponse(RepositoryConnectionError.UNSUPPORTED_MEDIA_TYPE, request);
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<ProblemDetail> notAcceptable(HttpServletRequest request) {
        return toResponse(RepositoryConnectionError.NOT_ACCEPTABLE, request);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> unexpected(HttpServletRequest request) {
        return toResponse(RepositoryConnectionError.INTERNAL_ERROR, request);
    }

    private ResponseEntity<ProblemDetail> toResponse(RepositoryConnectionError error, HttpServletRequest request) {
        var builder = ResponseEntity.status(error.getStatus())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore());
        if (error == RepositoryConnectionError.UNAUTHENTICATED) {
            builder.header("WWW-Authenticate", "Bearer");
        }
        if (error == RepositoryConnectionError.METHOD_NOT_ALLOWED) {
            builder.header("Allow", allowHeader(request));
        }
        return builder.body(body(error, request));
    }

    private static String allowHeader(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri.endsWith("/integrations/github/webhooks")
                || uri.endsWith("/disconnections")
                || uri.endsWith("/reauthorizations")) {
            return "POST";
        }
        if (uri.contains("/pull-requests") || uri.endsWith("/commits") || uri.endsWith("/connection")) {
            return "GET";
        }
        return uri.endsWith("/tracked-branches") ? "GET, PUT" : "GET, POST";
    }
}
