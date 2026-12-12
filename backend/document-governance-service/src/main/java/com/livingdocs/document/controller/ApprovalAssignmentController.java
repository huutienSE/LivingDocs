package com.livingdocs.document.controller;

import com.livingdocs.document.client.S01ApprovalAuthorizationClient;
import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.ApprovalAssignmentRequest;
import com.livingdocs.document.dto.response.ApprovalAssignmentView;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.service.ApprovalAssignmentService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

/** API-126: Manager delegates or reassigns approval of a version pending MANAGER_APPROVAL. */
@RestController
@RequestMapping(value = "/api/v1/document-versions/{versionId}/approval-assignments",
        produces = MediaType.APPLICATION_JSON_VALUE)
@RequiredArgsConstructor
public class ApprovalAssignmentController {
    private final ApprovalAssignmentService assignments;
    private final S01ApprovalAuthorizationClient authority;

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api126_post", tags = "S04 Public",
            summary = "Assign or reassign Manager final approval for a version")
    public ResponseEntity<SuccessResponse<ApprovalAssignmentView>> assign(@PathVariable UUID versionId,
                                                                          @Valid @RequestBody ApprovalAssignmentRequest body,
                                                                          @AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        var actor = authority.resolve(jwt);
        var view = assignments.assign(versionId, body, actor, jwt.getTokenValue(), correlation(request));
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.APPROVAL_ASSIGNED, view));
    }

    private static String correlation(HttpServletRequest request) {
        return (String) request.getAttribute(RequestCorrelationFilter.ATTRIBUTE);
    }
}
