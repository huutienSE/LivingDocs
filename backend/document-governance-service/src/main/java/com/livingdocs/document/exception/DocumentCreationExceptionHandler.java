package com.livingdocs.document.exception;

import com.livingdocs.document.controller.DocumentCreateController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Controller-scoped RFC 9457 Problem Details handler for API-100 document creation. */
@RestControllerAdvice(assignableTypes = DocumentCreateController.class)
@Order(-20)
@RequiredArgsConstructor
public class DocumentCreationExceptionHandler {
    private final ApiProblems problems;

    @ExceptionHandler(DocumentCreationException.class)
    public ResponseEntity<ProblemDetail> handleDocumentCreation(
            DocumentCreationException ex, HttpServletRequest request) {
        var errorCode = ex.getErrorCode();
        var problem = problems.create(request, errorCode.getStatus(), errorCode.getWireCode(), ex.getMessage());
        problem.setTitle(errorCode.getTitle());
        var builder = ResponseEntity.status(errorCode.getStatus()).contentType(MediaType.APPLICATION_PROBLEM_JSON);
        if (errorCode == DocumentCreationErrorCode.UNAUTHENTICATED) {
            builder.header("WWW-Authenticate", "Bearer");
        }
        return builder.body(problem);
    }

    @ExceptionHandler({
            HttpMessageNotReadableException.class,
            BindException.class,
            MethodArgumentTypeMismatchException.class,
            HandlerMethodValidationException.class,
            ConstraintViolationException.class,
            MissingRequestHeaderException.class
    })
    public ResponseEntity<ProblemDetail> handleInvalidRequest(Exception ex, HttpServletRequest request) {
        for (Throwable cause = ex.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof DocumentCreationException creationException) {
                return handleDocumentCreation(creationException, request);
            }
        }
        var errorCode = DocumentCreationErrorCode.INVALID_REQUEST;
        var problem = problems.create(
                request,
                errorCode.getStatus(),
                errorCode.getWireCode(),
                "Request fields, headers, or parameters are invalid.");
        problem.setTitle(errorCode.getTitle());
        return ResponseEntity.status(errorCode.getStatus())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    @ExceptionHandler({
            HttpRequestMethodNotSupportedException.class,
            HttpMediaTypeNotSupportedException.class,
            HttpMediaTypeNotAcceptableException.class
    })
    public ResponseEntity<ProblemDetail> handleTransport(Exception ex, HttpServletRequest request) {
        var error = (ErrorResponse) ex;
        var code = switch (error.getStatusCode().value()) {
            case 405 -> ReviewErrorCode.METHOD_NOT_ALLOWED;
            case 415 -> ReviewErrorCode.UNSUPPORTED_MEDIA_TYPE;
            default -> ReviewErrorCode.NOT_ACCEPTABLE;
        };
        var problem = problems.create(
                request, code.getStatus(), code.getWireCode(), code.getStatus().getReasonPhrase());
        return ResponseEntity.status(error.getStatusCode())
                .headers(error.getHeaders())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ProblemDetail> handlePersistence(DataAccessException ex, HttpServletRequest request) {
        // Never leak SQL, constraint names, or tenant identifiers in error payloads.
        var errorCode = DocumentCreationErrorCode.PERSISTENCE_ERROR;
        var problem = problems.create(
                request,
                errorCode.getStatus(),
                errorCode.getWireCode(),
                "Document could not be created. No changes were committed.");
        problem.setTitle(errorCode.getTitle());
        return ResponseEntity.status(errorCode.getStatus())
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem);
    }
}
