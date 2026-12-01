package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.dto.response.WorkspacePageResponse;
import com.livingdocs.identity.dto.response.WorkspaceResponse;
import com.livingdocs.identity.entity.Workspace;
import com.livingdocs.identity.exception.AdminConflictException;
import com.livingdocs.identity.exception.AuthorityException;
import com.livingdocs.identity.model.AuthorityCommands.CreateWorkspace;
import com.livingdocs.identity.repository.HttpAdminOperationRepository;
import com.livingdocs.identity.repository.WorkspaceRepository;
import com.livingdocs.identity.security.AuthorityWriteContext;
import com.livingdocs.identity.security.TenantContext;
import com.livingdocs.identity.service.AuthorityScopeVerifier;
import com.livingdocs.identity.service.WorkspaceAdministrationService;
import com.livingdocs.identity.service.WorkspaceAuthorityOperations;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class WorkspaceAdministrationServiceImpl implements WorkspaceAdministrationService {
    private final TenantContext reads;
    private final AuthorityWriteContext writer;
    private final AuthorityScopeVerifier scope;
    private final WorkspaceAuthorityOperations operations;
    private final WorkspaceRepository workspaces;
    private final HttpAdminOperationRepository idempotency;

    @Override
    public WorkspacePageResponse list(UUID actor, UUID tenantId, int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new IllegalArgumentException("Invalid pagination");
        }
        return reads.readInTenant(tenantId, () -> {
            requireOwner(tenantId, actor, false);
            // 4. Query Workspace ACTIVE thuộc Tenant, có phân trang.
            var result = workspaces.findByTenantIdAndStatus(tenantId, "ACTIVE",
                    PageRequest.of(page, size));
            return new WorkspacePageResponse(result.getContent().stream().map(this::response).toList(),
                    page, size, result.getTotalElements());
        });
    }

    @Override
    public Created create(UUID actor, UUID tenantId, UUID key, String name) {
        if (key == null || name == null || name.isBlank() || name.length() > 255) {
            throw new IllegalArgumentException("Workspace name and Idempotency-Key required");
        }
        String canonicalName = name.trim();

        // 3. Tạo SHA-256 hash từ Tenant + Actor + tên Workspace.
        // Dùng để phát hiện cùng Idempotency-Key nhưng payload khác.
        // Idempotency-Key: nhận diện cùng một hành động, tránh tạo trùng khi retry.
        // Request Hash: kiểm nội dung request có khớp với Key đã dùng không.
        // Key mới -> 201; cùng Key + cùng Hash -> 200; cùng Key + khác Hash -> 409.
        String hash = hash(tenantId + ":" + actor + ":" + canonicalName);
        return writer.asHuman(tenantId, actor, "Create Tenant Workspace",
                () -> requireOwner(tenantId, actor, true),
                () -> {
                    UUID workspaceId = UUID.randomUUID();

                    // Thử ghi nhận key + hash + workspaceId.
                    // xử lý retry
                    if (!idempotency.claim(key, tenantId, actor, hash, workspaceId)) {
                        //key đã được sử dụng --> lấy ra request của lượt gắn vớ key đó
                        // Key đã được sử dụng, đọc operation trước.
                        var applied = idempotency.find(key).orElseThrow(() ->
                                new AdminConflictException("Idempotency-Key already used"));
                        // Kiểm key cũ có cùng Tenant/Actor/payload không.
                        if (!tenantId.equals(applied.tenantId()) || !actor.equals(applied.actorId())
                                || !hash.equals(applied.requestHash())) {
                            throw new AdminConflictException("Idempotency-Key payload conflict");
                        }

                        // Retry hợp lệ: lấy Workspace đã tạo trước đó.
                        Workspace previous = workspaces.findById(applied.workspaceId())
                                .orElseThrow(() -> new AdminConflictException("Workspace unavailable"));
                        return new Created(response(previous), false);
                    }

                    // Key mới: tạo Workspace thực sự.
                    operations.create(new CreateWorkspace(tenantId, workspaceId, canonicalName));
                    return new Created(response(workspaces.findById(workspaceId).orElseThrow()), true);
                });
    }

    private void requireOwner(UUID tenantId, UUID actor, boolean ownershipChange) {
        try {
            scope.requireTenantOwner(tenantId, actor, ownershipChange);
        } catch (IllegalArgumentException ex) {
            throw new AuthorityException("TENANT_OWNER_REQUIRED");
        }
    }

    private WorkspaceResponse response(Workspace workspace) {
        return new WorkspaceResponse(workspace.getWorkspaceId(), workspace.getTenantId(),
                workspace.getName(), workspace.getStatus(), workspace.getCreatedAt());
    }

    private String hash(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
