package com.livingdocs.document.mapper;

import com.livingdocs.document.entity.ApprovalDecisionEntity;
import com.livingdocs.document.entity.DocumentAuditEntity;
import com.livingdocs.document.model.ManagerApprovalAudit;
import com.livingdocs.document.model.ManagerDecision;
import java.util.List;
import java.util.UUID;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface ApprovalPersistenceMapper {
    @Mapping(target = "newEntity", ignore = true)
    ApprovalDecisionEntity toEntity(ManagerDecision decision, String evidenceRefsJson, String responseSnapshot,
            UUID approvedContentRevisionId, String approvedContentHashAlgorithm, String approvedContentHash);

    @Mapping(target = "evidenceRefs", source = "evidenceRefs")
    ManagerDecision toModel(ApprovalDecisionEntity entity, List<UUID> evidenceRefs);

    @Mapping(target = "tenantId", source = "audit.before.tenantId")
    @Mapping(target = "documentId", source = "audit.before.documentId")
    @Mapping(target = "versionId", source = "audit.before.id")
    @Mapping(target = "workspaceId", source = "audit.before.workspaceId")
    @Mapping(target = "repositoryConnectionId", source = "audit.before.repositoryConnectionId")
    @Mapping(target = "actorRef", expression = "java(audit.actorId().toString())")
    @Mapping(target = "action", expression = "java(\"MANAGER_\" + audit.decision().decision().name())")
    @Mapping(target = "previousState", source = "audit.before.state")
    @Mapping(target = "newState", source = "audit.after.state")
    @Mapping(target = "sourceSha", source = "audit.before.sourceSha")
    @Mapping(target = "newEntity", ignore = true)
    DocumentAuditEntity toEntity(ManagerApprovalAudit audit, String metadataJson);
}
