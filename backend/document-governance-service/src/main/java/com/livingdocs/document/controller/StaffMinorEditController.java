package com.livingdocs.document.controller;

import com.livingdocs.document.config.RequestCorrelationFilter;
import com.livingdocs.document.dto.request.StaffMinorEditRequest;
import com.livingdocs.document.dto.response.*;
import com.livingdocs.document.exception.*;
import com.livingdocs.document.model.SuccessCode;
import com.livingdocs.document.security.StaffReadAccessResolver;
import com.livingdocs.document.service.StaffMinorEditService;
import io.swagger.v3.oas.annotations.*;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/v1/document-versions") @RequiredArgsConstructor
public class StaffMinorEditController {
    private final StaffMinorEditService service;
    private final StaffReadAccessResolver authority;

    @PatchMapping(value="/{versionId}/staff-edits",consumes="application/json",produces="application/json")
    @Operation(operationId="api119_patch",summary="Correct uniquely located prose without changing Staff Review",
            description="Only pure root prose paragraphs in canonical MARKDOWN/TEXT snapshots; original UTF-16 offsets, unique exact text, non-overlapping corrections. No heading/code/link/HTML/markup/front-matter edits, whole-candidate replacement or automatic anchor remap. Requires STAFF + DOCUMENT_STAFF_REVIEW and S01 API-039; repository-free fresh is unavailable. Preserves source/template binding, state/stage. Each success appends immutable editor history/audit and increments version revision. No idempotency replay; stale retry returns 412.",
            requestBody=@io.swagger.v3.oas.annotations.parameters.RequestBody(required=true,content=@Content(mediaType="application/json",schema=@Schema(implementation=StaffMinorEditRequest.class))))
    @ApiResponses({
        @ApiResponse(responseCode="200",description="Correction, editor identity and audit committed atomically",useReturnTypeSchema=true,headers={@Header(name="ETag",schema=@Schema(type="string")),@Header(name="Cache-Control",schema=@Schema(type="string",allowableValues="no-store")),@Header(name="X-Correlation-ID",schema=@Schema(type="string"))}),
        @ApiResponse(responseCode="400",description="Invalid JSON, fields, query or strong ETag",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="401",description="Invalid user JWT",headers=@Header(name="WWW-Authenticate",schema=@Schema(type="string",allowableValues="Bearer")),content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="403",description="Staff permission or fresh authorization denied",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="404",description="Version absent or outside tenant/workspace/repository scope",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="405",description="Unsupported method",headers=@Header(name="Allow",schema=@Schema(type="string")),content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="406",description="Unsupported response media",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="409",description="Wrong state, missing readable snapshot, or captured source/template/content changed",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="412",description="Version or content revision is stale",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="415",description="JSON required",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="422",description="Correction outside prose scope or incomplete persisted source binding",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="428",description="If-Match required",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="500",description="Persistence/timeout failure; no partial mutation",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class))),
        @ApiResponse(responseCode="503",description="S01 unavailable or unsupported fresh scope",content=@Content(mediaType="application/problem+json",schema=@Schema(implementation=ReviewProblem.class)))
    })
    public ResponseEntity<SuccessResponse<ReviewResponse>> edit(@PathVariable UUID versionId,@Valid @RequestBody StaffMinorEditRequest body,
            @Parameter(required=true,description="Strong version or complete API-116 context ETag; checks embedded version revision. Missing returns 428.")
            @RequestHeader(value="If-Match",required=false) String etag,@Parameter(hidden=true) @AuthenticationPrincipal Jwt jwt,HttpServletRequest request){
        if(!request.getParameterMap().isEmpty())throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST,"Query parameters are not accepted.");
        long expected=VersionEtags.require(versionId,etag);
        String correlation=(String)request.getAttribute(RequestCorrelationFilter.ATTRIBUTE);
        var result=service.edit(versionId,body,expected,authority.resolve(jwt,correlation),jwt.getTokenValue(),correlation);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).eTag(VersionEtags.format(versionId,result.getRevision()))
                .body(SuccessResponse.of(SuccessCode.STAFF_MINOR_EDITED,result));
    }
}
