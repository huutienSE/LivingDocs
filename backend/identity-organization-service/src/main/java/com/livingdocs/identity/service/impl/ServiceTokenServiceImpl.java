package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.dto.request.ServiceTokenRequest;
import com.livingdocs.identity.dto.response.ServiceTokenResponse;
import com.livingdocs.identity.security.ServiceJwtIssuer;
import com.livingdocs.identity.security.WorkloadCredentialRegistry;
import com.livingdocs.identity.security.WorkloadCredentialRegistry.InvalidWorkloadException;
import com.livingdocs.identity.service.RepositoryBindingClient;
import com.livingdocs.identity.service.ServiceTokenService;
import com.livingdocs.identity.repository.RepositoryGrantRepository;
import com.livingdocs.identity.security.TenantContext;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service @RequiredArgsConstructor
public class ServiceTokenServiceImpl implements ServiceTokenService {
    private static final Set<String> DOCUMENT_ACTIONS = Set.of("COLLECTION_CREATE", "DOCUMENT_AUTHOR", "DOCUMENT_STAFF_REVIEW",
            "DOCUMENT_FINAL_APPROVE", "DOCUMENT_PUBLISH");
    private static final Set<String> REPOSITORY_CONFIG_ACTIONS = Set.of(
            "TRACKED_BRANCH_READ", "TRACKED_BRANCH_CONFIGURE");
    private static final Set<String> INTELLIGENCE_ACTIONS = Set.of(
            "ANALYSIS_READ", "ANALYSIS_TRIGGER", "DRIFT_READ",
            "DRIFT_DISMISS", "DRIFT_SUGGESTION_DECIDE", "DRIFT_POLICY_CONFIGURE");
    private final WorkloadCredentialRegistry registry;
    private final ServiceJwtIssuer issuer;
    private final RepositoryBindingClient bindings;
    private final RepositoryGrantRepository grants;
    private final TenantContext tenants;
    private final AuthorityInvariants checks;

    private static final String AI_EXECUTIONS_PATH = "/internal/v1/ai/executions";
    private static final String CANDIDATES_PATH = "/internal/v1/document-candidates";
    private static final String UUID_PATH = "/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final String EXECUTION_ID_PATH = AI_EXECUTIONS_PATH
            + UUID_PATH;

    @Override
    public ServiceTokenResponse issue(String basicAuthorization, ServiceTokenRequest request) {
        String[] pair;
        try {
            if (basicAuthorization == null || !basicAuthorization.startsWith("Basic ")) throw new InvalidWorkloadException();

            // base64 là chuỗi của cặp usernamw:password
            //cắt bỏ 6 kí tự "Basic ", giải mã về chuối TF_8
            String decoded = new String(Base64.getDecoder().decode(basicAuthorization.substring(6)), StandardCharsets.UTF_8);

            // tách thành 2 phần theo :
            pair = decoded.split(":", 2);
            if (pair.length != 2) throw new InvalidWorkloadException();

        } catch (IllegalArgumentException ex) {
            throw new InvalidWorkloadException();
        }

        // xác thực danh tính service
        // xác định đúng service đã đăng ký và đúng secret
        // Tiếp theo: so sánh yêu cầu ServiceTokenRequest với policy
        // trong workload vừa nhận.
        var workload = registry.authenticate(pair[0], pair[1]); // danh sách các quyen duoc cau hinh cho service

        /* allowed = true khi:
        // - audience yêu cầu thuộc danh sách service đích được phép.
        // - operation yêu cầu thuộc danh sách operation được phép.
        // - tenantId thuộc danh sách Tenant được cấu hình.
        // - HTTP method khớp operation được phê duyệt.
         */
        boolean allowed = workload.audiences().contains(request.getAudience())
                && workload.operations().contains(request.getOperation())
                && workload.tenantIds().contains(request.getTenantId().toString())
                && methodAllowed(request);

        // TRƯỜNG HỢP 1: Service muốn xin token để gọi S01 API-039.
        // Trong Flow 1: - S02 được xin token kiểm quyền REPOSITORY_CONNECT của Developer An.
        // - S04 được xin token kiểm quyền các thao tác tài liệu.
        // - Gửi đến đúng S01 internal audience/path.
        // - Chỉ rõ Workspace.
        // - Gắn với User JWT qua actorTokenSha256.
        // Với REPOSITORY_CONNECT: repositoryConnectionId phải null
        // vì Connection chưa được tạo.
        // Với DOCUMENT_*: repositoryConnectionId bắt buộc có
        // theo contract PR2 hiện tại.

        // TRƯỜNG HỢP 2: Service muốn xin token để gọi S02 Source APIs.
        // source:validate - Caller: S03, S04. Kiểm tra source SHA của tài liệu qua API-070.
        // source:resolve  - Caller: S03, S04. Lấy authoritative source snapshot qua API-069.
        // source:content  - Caller: S03 (MANIFEST/FILE), S04 (INSPECT_PATHS qua API-071).
        // Cả ba:
        // - Phải gọi đúng S02 internal audience/path.
        // - Phải có Workspace và Repository Connection.
        // - Không mang action kiểm quyền người dùng.
        // - Không cần actorTokenSha256 vì đây là service-only operation.

        //*1. Đúng workload: S03 hoặc S04 cho validate, resolve, và content (S02 giới hạn mode INSPECT_PATHS cho S04).
        //* 2. Đúng operation và HTTP path.
        //* 3. Audience phải là S02 internal.
        //* 4. Có Workspace ID và Repository Connection ID.
        //* 5. Không mang action hoặc actorTokenSha256.

        // TRƯỜNG HỢP 3 — FLOW 2 C2: Cấp Service JWT để S03 gọi S04 API-171.
        // Mục đích: tìm các tài liệu/phiên bản liên kết với đường dẫn hoặc symbol code thay đổi.
        // Chỉ cấp quyền khi đúng API S04, đúng Workspace/Repository và repository binding còn ACTIVE.
        // Đây là bước cấp quyền, chưa thực hiện tra cứu tài liệu.
        if ("authorization:evaluate".equals(request.getOperation())) {
            allowed &= request.getAction() != null
                    && ("s02".equals(workload.id()) && ("REPOSITORY_CONNECT".equals(request.getAction())
                    || REPOSITORY_CONFIG_ACTIONS.contains(request.getAction()))
                    || "s03".equals(workload.id()) && INTELLIGENCE_ACTIONS.contains(request.getAction())
                    || "s04".equals(workload.id()) && DOCUMENT_ACTIONS.contains(request.getAction()))
                    && "livingdocs-s01-internal".equals(request.getAudience())
                    && "/internal/v1/authorization/evaluate".equals(request.getPath())
                    && request.getWorkspaceId() != null
                    && request.getActorTokenSha256() != null
                    && request.getActorTokenSha256().matches("[0-9a-f]{64}")
                    && (("REPOSITORY_CONNECT".equals(request.getAction()) || "COLLECTION_CREATE".equals(request.getAction()))
                            == (request.getRepositoryConnectionId() == null));
        } else if ("source:validate".equals(request.getOperation())
                || "source:resolve".equals(request.getOperation())
                || "source:content".equals(request.getOperation())) {
            allowed &= ("source:validate".equals(request.getOperation())
                    && ("s03".equals(workload.id()) || "s04".equals(workload.id()))
                    && "/internal/v1/source/validate".equals(request.getPath())
                    || "source:resolve".equals(request.getOperation())
                    && ("s03".equals(workload.id()) || "s04".equals(workload.id()))
                    && "/internal/v1/source/resolve".equals(request.getPath())
                    || "source:content".equals(request.getOperation())
                    && ("s03".equals(workload.id()) || "s04".equals(workload.id()))
                    && "/internal/v1/source/content".equals(request.getPath()))
                    && "livingdocs-s02-internal".equals(request.getAudience())
                    && request.getWorkspaceId() != null && request.getRepositoryConnectionId() != null
                    && request.getAction() == null && request.getActorTokenSha256() == null;
        } else if ("revalidation:impact".equals(request.getOperation())) {
            allowed &= "s04".equals(workload.id())
                    && "livingdocs-s03-internal".equals(request.getAudience())
                    && "/internal/v1/revalidation/impact".equals(request.getPath())
                    && backgroundScope(request);
        } else if ("document-mapping:lookup".equals(request.getOperation())) {
            allowed &= "s03".equals(workload.id())
                    && "livingdocs-s04-internal".equals(request.getAudience())
                    && "/internal/v1/documents/source-links/lookup".equals(request.getPath())
                    && request.getWorkspaceId() != null && request.getRepositoryConnectionId() != null
                    && request.getAction() == null && request.getActorTokenSha256() == null;
        } else if ("ai:index-sync".equals(request.getOperation()) || "ai:context:retrieve".equals(request.getOperation())) {
            allowed &= "s03".equals(workload.id())
                    && "livingdocs-s05-internal".equals(request.getAudience())
                    && ("ai:index-sync".equals(request.getOperation())
                        ? "/internal/v1/ai/index-sync"
                        : "/internal/v1/ai/context/retrieval").equals(request.getPath())
                    && backgroundScope(request);
        } else if (request.getOperation().startsWith("ai:execution:")) {
            allowed &= "s03".equals(workload.id())
                    && "livingdocs-s05-internal".equals(request.getAudience())
                    && executionPathAllowed(request) && backgroundScope(request);
        } else if ("document-context:read".equals(request.getOperation())) {
            allowed &= "s05".equals(workload.id())
                    && "livingdocs-s04-internal".equals(request.getAudience())
                    && "/internal/v1/documents/context".equals(request.getPath())
                    && backgroundScope(request);
        } else if ("document-candidate:write".equals(request.getOperation())
                || "document-candidate:read".equals(request.getOperation())) {
            allowed &= "s03".equals(workload.id())
                    && "livingdocs-s04-internal".equals(request.getAudience())
                    && ("document-candidate:write".equals(request.getOperation())
                        ? CANDIDATES_PATH.equals(request.getPath())
                        : request.getPath().matches(CANDIDATES_PATH + UUID_PATH))
                    && backgroundScope(request);
        } else if ("source:candidate-validate".equals(request.getOperation())) {
            allowed &= "s04".equals(workload.id())
                    && "livingdocs-s02-internal".equals(request.getAudience())
                    && "/internal/v1/source/validate".equals(request.getPath())
                    && backgroundScope(request);
        } else allowed = false;
        if (!allowed) throw new WorkloadScopeException();
        if (!"authorization:evaluate".equals(request.getOperation())) {
            var binding = bindings.lookup(request.getTenantId(), request.getWorkspaceId(),
                    request.getRepositoryConnectionId());
            if (binding == null || !binding.activeFor(request.getTenantId(), request.getWorkspaceId(),
                    request.getRepositoryConnectionId(), 1)) throw new WorkloadScopeException();
            // Read after the remote lookup so a grant revoked while S02 responds cannot authorize issuance.
            Long revision = tenants.readInTenant(request.getTenantId(), () -> authorizationRevision(request, binding.revision()));
            return new ServiceTokenResponse(issuer.issue(workload.id(), request, binding.revision(), revision), "Bearer", 60);
        }
        return new ServiceTokenResponse(issuer.issue(workload.id(), request), "Bearer", 60);
    }

    private static boolean methodAllowed(ServiceTokenRequest request) {
        return switch (request.getOperation()) {
            case "ai:execution:status", "ai:execution:result", "document-candidate:read" ->
                    "GET".equals(request.getMethod());
            default -> "POST".equals(request.getMethod());
        };
    }

    private static boolean executionPathAllowed(ServiceTokenRequest request) {
        String path = request.getPath();
        return switch (request.getOperation()) {
            case "ai:execution:create" -> AI_EXECUTIONS_PATH.equals(path);
            case "ai:execution:status" -> path.matches(EXECUTION_ID_PATH);
            case "ai:execution:result" -> path.matches(EXECUTION_ID_PATH + "/result");
            case "ai:execution:cancel" -> path.matches(EXECUTION_ID_PATH + "/cancel");
            default -> false;
        };
    }

    private static boolean backgroundScope(ServiceTokenRequest request) {
        return request.getWorkspaceId() != null && request.getRepositoryConnectionId() != null
                && request.getAction() == null && request.getActorTokenSha256() == null;
    }

    private Long authorizationRevision(ServiceTokenRequest request, long bindingRevision) {
        try {
            var tenant = checks.activeTenant(request.getTenantId());
            checks.activeWorkspace(request.getTenantId(), request.getWorkspaceId());
            boolean valid = grants.findScoped(request.getTenantId(), request.getWorkspaceId()).stream()
                    .filter(grant -> request.getRepositoryConnectionId().equals(grant.getRepositoryConnectionId())
                            && grant.isEffectiveCandidate() && grant.getEndedAt() == null
                            && grant.getVerifiedBindingRevision() == bindingRevision)
                    .anyMatch(grant -> {
                        try {
                            var member = checks.activeWorkspaceMember(request.getTenantId(), request.getWorkspaceId(),
                                    grant.getWorkspaceMembershipId());
                            checks.activeIdentity(member.getIdentityId());
                            return true;
                        } catch (IllegalArgumentException inactive) {
                            return false;
                        }
                    });
            if (!valid) throw new WorkloadScopeException();
            return tenant.getAuthzRevision();
        } catch (IllegalArgumentException inactive) {
            throw new WorkloadScopeException();
        }
    }

    public static class WorkloadScopeException extends RuntimeException {}
}
