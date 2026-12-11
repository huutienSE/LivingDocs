package com.livingdocs.document.repository;

import com.livingdocs.document.mapper.ApprovalPersistenceMapper;
import com.livingdocs.document.mapper.ReviewPersistenceMapper;
import com.livingdocs.document.model.DocumentAudit;
import com.livingdocs.document.model.ManagerApprovalAudit;
import java.util.LinkedHashMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
@RequiredArgsConstructor
public class DocumentAuditRepository {
    private final DocumentAuditJpaRepository audits;
    private final ReviewPersistenceMapper mapper;
    private final ApprovalPersistenceMapper approvalMapper;
    private final JsonMapper json;

    public void insert(DocumentAudit a) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("decisionId", a.decision().id());
        metadata.put("previousReviewStage", a.before().reviewStage());
        metadata.put("newReviewStage", a.after().reviewStage());
        metadata.put("previousRevision", a.before().revision());
        metadata.put("newRevision", a.after().revision());
        metadata.put("evidenceRefs", a.decision().evidenceRefs());
        metadata.put("correlationId", a.correlationId());
        if (a.sourceValidation() != null) metadata.put("sourceValidation", a.sourceValidation());
        metadata.put("authorization", a.authorization());
        audits.saveAndFlush(mapper.toEntity(a, json.writeValueAsString(metadata)));
    }

    public void insert(ManagerApprovalAudit a) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.put("decisionId", a.decision().id());
        metadata.put("decision", a.decision().decision().name());
        metadata.put("roundNo", a.decision().roundNo());
        metadata.put("previousReviewStage", a.before().reviewStage());
        metadata.put("newReviewStage", a.after().reviewStage());
        metadata.put("previousRevision", a.before().revision());
        metadata.put("newRevision", a.after().revision());
        metadata.put("evidenceRefs", a.decision().evidenceRefs());
        metadata.put("correlationId", a.correlationId());
        if (a.sourceValidation() != null) metadata.put("sourceValidation", a.sourceValidation());
        metadata.put("authorization", a.authorization());
        if (a.contentRevisionId() != null) metadata.put("contentRevisionId", a.contentRevisionId());
        audits.saveAndFlush(approvalMapper.toEntity(a, json.writeValueAsString(metadata)));
    }
}
