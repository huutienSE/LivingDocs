package com.livingdocs.document.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity @Table(schema = "document", name = "template_versions") @Immutable
@Getter @NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DocumentTemplateVersionEntity {
    @Id @Column(name = "template_version_id") private UUID id;
    @Column(name = "tenant_id", nullable = false) private UUID tenantId;
    @Column(name = "template_id", nullable = false) private UUID templateId;
    @Column(name = "version_no", nullable = false) private int versionNo;
    @Column(name = "structure_ref", nullable = false, columnDefinition = "text") private String structureRef;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name = "sections", nullable = false, columnDefinition = "jsonb")
    private String sectionsJson;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name = "placeholders", nullable = false, columnDefinition = "jsonb")
    private String placeholdersJson;
    @JdbcTypeCode(SqlTypes.JSON) @Column(name = "formatting_rules", nullable = false, columnDefinition = "jsonb")
    private String formattingRulesJson;
    @Column(name = "published_at") private Instant publishedAt;
    @Column(name = "created_at", nullable = false) private Instant createdAt;

    public static DocumentTemplateVersionEntity create(
            UUID id, UUID tenantId, UUID templateId, int versionNo, String structureRef,
            String sectionsJson, String placeholdersJson, String formattingRulesJson, Instant now) {
        var entity = new DocumentTemplateVersionEntity();
        entity.id = id;
        entity.tenantId = tenantId;
        entity.templateId = templateId;
        entity.versionNo = versionNo;
        entity.structureRef = structureRef;
        entity.sectionsJson = sectionsJson;
        entity.placeholdersJson = placeholdersJson;
        entity.formattingRulesJson = formattingRulesJson;
        entity.publishedAt = now;
        entity.createdAt = now;
        return entity;
    }
}
