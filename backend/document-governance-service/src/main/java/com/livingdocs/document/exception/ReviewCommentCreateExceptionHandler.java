package com.livingdocs.document.exception;

import com.livingdocs.document.controller.ReviewCommentCreateController;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice(assignableTypes=ReviewCommentCreateController.class) @Order(-20) @RequiredArgsConstructor
public class ReviewCommentCreateExceptionHandler {
    private final ApiProblems problems;
    @ExceptionHandler(DataAccessException.class)
    public ProblemDetail persistence(DataAccessException error, HttpServletRequest request) {
        return problems.create(request, ReviewErrorCode.PERSISTENCE_ERROR, "Comment and audit could not be stored. No changes were committed.");
    }
}
