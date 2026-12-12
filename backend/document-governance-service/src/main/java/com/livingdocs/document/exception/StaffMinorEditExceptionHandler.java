package com.livingdocs.document.exception;

import com.livingdocs.document.controller.StaffMinorEditController;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice(assignableTypes=StaffMinorEditController.class) @Order(-20) @RequiredArgsConstructor
public class StaffMinorEditExceptionHandler {
    private final ApiProblems problems;
    @ExceptionHandler(DataAccessException.class)
    public ProblemDetail persistence(DataAccessException e,HttpServletRequest request){
        return problems.create(request,ReviewErrorCode.PERSISTENCE_ERROR,"Correction, version and audit could not be stored. No changes were committed.");
    }
}
