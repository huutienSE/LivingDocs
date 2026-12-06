package com.livingdocs.document.exception;

import com.livingdocs.document.controller.ApprovalHistoryController;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = ApprovalHistoryController.class)
@Order(-20)
@RequiredArgsConstructor
public class ApprovalHistoryExceptionHandler {
    private final ApiProblems problems;

    @ExceptionHandler(InsufficientReviewScopeException.class)
    public ProblemDetail forbidden(InsufficientReviewScopeException error, HttpServletRequest request) {
        return problems.create(request, ReviewErrorCode.REVIEW_FORBIDDEN,
                "Document read access to this resource is required.");
    }

    @ExceptionHandler(DataAccessException.class)
    public ProblemDetail persistence(DataAccessException error, HttpServletRequest request) {
        return problems.create(request, ReviewErrorCode.PERSISTENCE_ERROR,
                "The approval history could not be read.");
    }
}
