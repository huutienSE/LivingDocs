package com.livingdocs.controller;

import com.livingdocs.dto.request.*;
import com.livingdocs.dto.response.*;
import com.livingdocs.exception.*;
import com.livingdocs.mapper.SourceHttpMapper;
import com.livingdocs.model.SuccessCode;
import com.livingdocs.model.ValidationReason;
import com.livingdocs.model.ValidationStatus;
import com.livingdocs.security.SourceServiceAuthentication;
import com.livingdocs.service.SourceResolveService;
import com.livingdocs.service.SourceContentService;
import com.livingdocs.service.SourceValidationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@Slf4j
@RequestMapping("/internal/v1/source")
@SecurityRequirement(name = "serviceAuth")
public class SourceController {
    private final SourceResolveService resolver;
    private final SourceValidationService validator;
    private final SourceContentService content;
    private final SourceHttpMapper mapper;


    /**
     * API-069: Xác định phiên bản mã nguồn hiện tại của Branch hoặc Pull Request.
     *
     * Được S03 và S04 gọi để lấy commit SHA và thông tin nguồn
     * đã được S02 xác minh và ghi nhận.
     *
     */
    //xác định phiên bản mã nguồn hiện tại của một Branch hoặc Pull Request trên GitHub, cho s03 và s04 sử dụng cho việc tạo check docs và thu thập evidence để chuân bị bước phân tich docs driff
    // xác minh code hiện tại thuộc commit nào
    // API-069: S03/S04 gọi để xác định commit HEAD hiện hành của PR/Branch,
    // xác minh và ghi nhận trạng thái source trước khi sử dụng.
    @PostMapping(value = "/resolve", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api069_post", summary = "Resolve authoritative source head",
            description = "Accepts scoped S01 Service JWTs from workload:s03 or workload:s04 with source:resolve.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = SourceResolveHttpRequest.class),
                            examples = @ExampleObject(value = """
                                    {"repositoryConnectionId":"33333333-3333-4333-8333-333333333333","targetKind":"TRACKED_BRANCH","targetRef":"refs/heads/main"}
                                    """))))
    public ResponseEntity<SuccessResponse<SourceSnapshotView>> resolve(@Valid @RequestBody SourceResolveHttpRequest body,
                                                                     SourceServiceAuthentication identity) {
        checkTarget(body.getTargetKind(), body.getTargetRef());
        var request = mapper.toDomain(body);
        var result = resolver.resolve(identity.authorize(request.repositoryConnectionId()), request);
        if (!"ABSENT".equals(result.targetState())) requireCurrent(result.reason());
        log.atInfo().addKeyValue("operation", "resolve").addKeyValue("outcome", "CURRENT").log("Source request completed");
        return ResponseEntity.ok(SuccessResponse.of(SuccessCode.SOURCE_RESOLVED, mapper.toSnapshot(result)));
    }

    // API-070: S03/S04 gọi để kiểm tra SHA và cấu hình nguồn đã ghi nhận
    // có còn hợp lệ hay không; trả bằng chứng xác minh có thời hạn.
    // có nhiều phiên bản commit. có thể code đã có commit mới nhưng vẫn đã gửi request phân tích commit cũ. validate để xác định biệt đó
    @PostMapping(value = "/validate", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api070_post", summary = "Validate bound source head",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = SourceValidateHttpRequest.class),
                            examples = @ExampleObject(value = """
                                    {"repositoryConnectionId":"33333333-3333-4333-8333-333333333333","targetKind":"TRACKED_BRANCH","targetRef":"refs/heads/main","boundHeadSha":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","configRevision":"v1:1:1"}
                                    """))))
    public ResponseEntity<SuccessResponse<SourceValidationReceipt>> validate(@Valid @RequestBody SourceValidateHttpRequest body,
                                                                          SourceServiceAuthentication identity) {
        checkTarget(body.getTargetKind(), body.getTargetRef());
        var request = mapper.toDomain(body);
        boolean candidate = identity.getAuthorities().stream()
                .anyMatch(authority -> "source:candidate-validate".equals(authority.getAuthority()));
        if (candidate && (!"workload:s04".equals(identity.getName()) || request.eventAuthority() == null
                || !"TRACKED_BRANCH".equals(body.getTargetKind().name()))) {
            throw new SourceApiException(SourceApiError.FORBIDDEN_SCOPE);
        }
        if (!candidate && request.eventAuthority() != null && !"s03".equals(identity.getName())
                && !"workload:s03".equals(identity.getName())) {
            throw new SourceApiException(SourceApiError.FORBIDDEN_SCOPE);
        }
        if (candidate) {
            var event = request.eventAuthority();
            request = new com.livingdocs.model.SourceValidationRequest(request.repositoryConnectionId(),
                    request.targetKind(), request.targetRef(), request.expectedHeadSha(), request.expectedConfigRevision(),
                    new com.livingdocs.model.SourceValidationRequest.EventAuthority(event.bindingRevision(),
                            event.policyRevision(), event.targetGeneration(), event.providerRepositoryId(),
                            event.sourceRepositoryId(), event.prBaseRef(), event.prBaseSha(), event.prMergeBaseSha(), true));
        }
        var result = validator.validate(identity.authorize(request.repositoryConnectionId()), request);
        requireCurrent(result.reason());
        if (result.validationStatus() != ValidationStatus.PASS) throw new SourceApiException(SourceApiError.INTERNAL_ERROR);
        if (!Instant.now().isBefore(result.expiresAt())) throw new SourceApiException(SourceApiError.VALIDATION_EXPIRED);
        log.atInfo().addKeyValue("operation", "validate").addKeyValue("outcome", "CURRENT")
                .addKeyValue("validationId", result.validationId()).log("Source request completed");
        var receipt = mapper.toReceipt(result);
        if (request.eventAuthority() != null) receipt.setEventAuthorityVerified(true);
        return ResponseEntity.ok(SuccessResponse.of(SuccessCode.SOURCE_VALIDATED, receipt));
    }

    // API-071 (C2 & S04 evidence): S03 gọi để lấy danh sách file thay đổi/nội dung code;
    // S04 chỉ được phép gọi mode INSPECT_PATHS để kiểm tra sự tồn tại của path tại headSha.
    @PostMapping(value = "/content", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(operationId = "api071_post", summary = "Read exact source comparison, bounded content, or path availability",
            description = "workload:s03 supports MANIFEST, FILE, and INSPECT_PATHS; workload:s04 is restricted to INSPECT_PATHS. Incomplete comparison is explicitly PARTIAL and cannot prove no impact.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(schema = @Schema(implementation = SourceContentHttpRequest.class),
                            examples = @ExampleObject(value = """
                                    {"repositoryConnectionId":"33333333-3333-4333-8333-333333333333","targetKind":"TRACKED_BRANCH","targetRef":"refs/heads/main","headSha":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","baseSha":"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb","targetGeneration":1,"configRevision":"v1:1:1","snapshotFingerprint":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","mode":"MANIFEST","page":0,"size":50}
                                    """))))
    public ResponseEntity<SuccessResponse<SourceContentService.Result>> content(
            @Valid @RequestBody SourceContentHttpRequest body, SourceServiceAuthentication identity) {
        checkTarget(body.getTargetKind(), body.getTargetRef());
        var request = mapper.toDomain(body);
        String caller = identity.getName();
        if (request.mode() == SourceContentHttpRequest.Mode.DEPENDENCY_FILE
                && !"s03".equals(caller) && !"workload:s03".equals(caller)) {
            throw new SourceApiException(SourceApiError.FORBIDDEN_SCOPE);
        }
        if (request.mode() != SourceContentHttpRequest.Mode.INSPECT_PATHS
                && ("s04".equals(caller) || "workload:s04".equals(caller))) {
            throw new SourceApiException(SourceApiError.FORBIDDEN_SCOPE);
        }
        var result = content.read(identity.authorize(request.repositoryConnectionId()), request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SuccessResponse.of(SuccessCode.SOURCE_CONTENT_READ, result));
    }

    private static void checkTarget(SourceTargetKind kind, String ref) {
        if (!kind.toDomain().isValidRef(ref)) throw new SourceApiException(SourceApiError.INVALID_REQUEST);
    }

    private static void requireCurrent(ValidationReason reason) {
        if (reason != ValidationReason.CURRENT) throw new SourceApiException(SourceApiError.from(reason));
    }
}
