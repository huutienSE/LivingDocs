package com.livingdocs.document.exception;

import com.livingdocs.document.controller.TemplateController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = TemplateController.class)
@Order(-20)
@RequiredArgsConstructor
public class TemplateExceptionHandler {
    private final ApiProblems problems;

    @ExceptionHandler(TemplateException.class)
    public ResponseEntity<ProblemDetail> handleTemplate(TemplateException ex, HttpServletRequest request) {
        return problem(request, ex.getCode().getStatus(), ex.getCode().getWireCode(), ex.getMessage());
    }

    @ExceptionHandler(ReviewRequestException.class)
    public ResponseEntity<ProblemDetail> handleReviewRequest(ReviewRequestException ex, HttpServletRequest request) {
        return problem(request, ex.getErrorCode().getStatus(), ex.getErrorCode().getWireCode(), ex.getMessage());
    }

    @ExceptionHandler(ReviewAuthenticationRequiredException.class)
    public ResponseEntity<ProblemDetail> handleAuth(HttpServletRequest request) {
        return problem(request, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Authentication is required.");
    }

    @ExceptionHandler(InsufficientReviewScopeException.class)
    public ResponseEntity<ProblemDetail> handleForbidden(HttpServletRequest request) {
        return problem(request, HttpStatus.FORBIDDEN, "TEMPLATE_FORBIDDEN", "Template access is not authorized.");
    }

    @ExceptionHandler(ReviewAuthorizationUnavailableException.class)
    public ResponseEntity<ProblemDetail> handleUnavailable(HttpServletRequest request) {
        return problem(request, HttpStatus.SERVICE_UNAVAILABLE, "AUTHORIZATION_UNAVAILABLE",
                "S01 authorization is unavailable.");
    }

    @ExceptionHandler(S01AuthorityException.class)
    public ResponseEntity<ProblemDetail> handleAuthority(S01AuthorityException ex, HttpServletRequest request) {
        return switch (ex.getKind()) {
            case UNAUTHENTICATED -> problem(request, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED",
                    "Authentication is required.");
            case FORBIDDEN -> problem(request, HttpStatus.FORBIDDEN, "TEMPLATE_FORBIDDEN",
                    "Template access is not authorized.");
            case UNAVAILABLE -> problem(request, HttpStatus.SERVICE_UNAVAILABLE, "AUTHORIZATION_UNAVAILABLE",
                    "S01 authorization is unavailable.");
        };
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, BindException.class,
            MethodArgumentTypeMismatchException.class, HandlerMethodValidationException.class,
            ConstraintViolationException.class})
    public ResponseEntity<ProblemDetail> handleInvalidRequest(HttpServletRequest request) {
        return problem(request, HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "Template request fields are invalid.");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ProblemDetail> handleMediaType(HttpServletRequest request) {
        return problem(request, HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "Use application/json.");
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ProblemDetail> handlePersistence(HttpServletRequest request) {
        return problem(request, HttpStatus.INTERNAL_SERVER_ERROR, "PERSISTENCE_ERROR",
                "The Template operation could not be completed.");
    }

    private ResponseEntity<ProblemDetail> problem(HttpServletRequest request, HttpStatus status, String code,
            String detail) {
        var response = ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .cacheControl(CacheControl.noStore());
        if (status == HttpStatus.UNAUTHORIZED) response.header("WWW-Authenticate", "Bearer");
        return response.body(problems.create(request, status, code, detail));
    }
}
