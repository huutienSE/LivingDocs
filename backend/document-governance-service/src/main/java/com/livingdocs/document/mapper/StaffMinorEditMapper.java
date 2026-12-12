package com.livingdocs.document.mapper;

import com.livingdocs.document.entity.*;
import com.livingdocs.document.model.*;
import java.time.Instant;
import java.util.UUID;
import org.mapstruct.*;

@Mapper(componentModel="spring",unmappedTargetPolicy=ReportingPolicy.ERROR)
public interface StaffMinorEditMapper {
    default DocumentAuditEntity audit(DocumentVersion before,DocumentVersion after,UUID actor,Instant at,String metadata){
        return DocumentAuditEntity.builder().id(UUID.randomUUID()).tenantId(before.tenantId()).documentId(before.documentId())
                .versionId(before.id()).workspaceId(before.workspaceId()).repositoryConnectionId(before.repositoryConnectionId())
                .actorRef(actor.toString()).action("STAFF_MINOR_EDITED").previousState(before.state()).newState(after.state())
                .sourceSha(before.sourceSha()).occurredAt(at).metadataJson(metadata).build();
    }
}
