package com.livingdocs.document.repository;

import com.livingdocs.document.mapper.ApprovalPersistenceMapper;
import com.livingdocs.document.model.ManagerDecision;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
@RequiredArgsConstructor
public class ApprovalDecisionRepository {
    private final ApprovalDecisionJpaRepository decisions;
    private final JsonMapper json;
    private final ApprovalPersistenceMapper mapper;

    public Optional<ManagerDecision> findRequest(UUID tenant, UUID version, UUID actor, String key) {
        return decisions.findByTenantIdAndVersionIdAndApproverIdAndIdempotencyKey(tenant, version, actor, key)
                .map(d -> mapper.toModel(d,
                        json.readValue(d.getEvidenceRefsJson(), new TypeReference<List<UUID>>() {})));
    }

    public int nextRound(UUID tenant, UUID version) {
        // The version row is locked before allocating a new manager approval round.
        return decisions.nextRound(tenant, version);
    }

    public Optional<String> responseSnapshot(UUID tenantId, UUID decisionId) {
        return Optional.ofNullable(decisions.responseSnapshot(tenantId, decisionId));
    }

    public void insert(ManagerDecision d, String responseSnapshot, com.livingdocs.document.entity.DocumentContentRevisionEntity content) {
        // Persist assigned UUIDs as new rows; never merge append-only history.
        decisions.saveAndFlush(mapper.toEntity(d, json.writeValueAsString(d.evidenceRefs()), responseSnapshot,
                content == null ? null : content.getId(), content == null ? null : content.getHashAlgorithm(),
                content == null ? null : content.getContentHash()));
    }
}
