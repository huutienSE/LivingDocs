package com.livingdocs.document.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(schema = "document", name = "document_templates")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DocumentTemplateEntity {
    @Id
    @Column(name = "template_id")
    private UUID id;
    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;
    @Column(name = "scope_type", nullable = false, length = 16, updatable = false)
    private String scopeType;
    @Column(name = "scope_ref", nullable = false, updatable = false)
    private UUID scopeRef;
    @Column(nullable = false, length = 255)
    private String name;
    @Column(name = "document_type", nullable = false, length = 100)
    private String documentType;
    @Column(nullable = false, length = 32)
    private String status;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static DocumentTemplateEntity activeWorkspace(
            UUID id, UUID tenantId, UUID workspaceId, String name, String documentType, Instant now) {
        var entity = new DocumentTemplateEntity();
        entity.id = id;
        entity.tenantId = tenantId;
        entity.scopeType = "WORKSPACE";
        entity.scopeRef = workspaceId;
        entity.name = name;
        entity.documentType = documentType;
        entity.status = "ACTIVE";
        entity.createdAt = now;
        entity.updatedAt = now;
        return entity;
    }

    public void applyUpdate(String newName, String newDocumentType, Instant now) {
        if (newName != null) {
            this.name = newName;
        }
        if (newDocumentType != null) {
            this.documentType = newDocumentType;
        }
        this.updatedAt = now;
    }
}
