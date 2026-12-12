package com.livingdocs.repository;

import com.livingdocs.webhook.EffectiveTriggerPolicy;
import jakarta.persistence.EntityManager;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository @RequiredArgsConstructor
public class EffectiveTriggerPolicyStore {
    private final EntityManager em;
    private final JsonMapper json;
    @Transactional(propagation=Propagation.REQUIRES_NEW, isolation=Isolation.REPEATABLE_READ, readOnly=true)
    public EffectiveTriggerPolicy read(UUID tenant, UUID workspace, UUID repository) {
        em.createNativeQuery("select set_config('app.tenant_id',:tenant,true), set_config('statement_timeout','1000ms',true)")
                .setParameter("tenant",tenant.toString()).getSingleResult();
        return readInternal(tenant, workspace, repository);
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public EffectiveTriggerPolicy readInTransaction(UUID tenant, UUID workspace, UUID repository) {
        em.createNativeQuery("select set_config('app.tenant_id',:tenant,true)")
                .setParameter("tenant",tenant.toString()).getSingleResult();
        return readInternal(tenant, workspace, repository);
    }

    private EffectiveTriggerPolicy readInternal(UUID tenant, UUID workspace, UUID repository) {
        var rows = em.createNativeQuery("""
                select distinct on (scope_type) scope_type, rules::text, authority_revision
                from repository.trigger_policy_revisions
                where scope_type='PLATFORM' or (tenant_id=:tenant and
                  ((scope_type='WORKSPACE' and scope_ref=:workspace) or (scope_type='REPOSITORY' and scope_ref=:repository)))
                order by scope_type, revision desc
                """).setParameter("tenant",tenant).setParameter("workspace",workspace).setParameter("repository",repository).getResultList();
        Map<String,Map<String,Object>> layers = new HashMap<>(); long revision=0;
        for (Object item : rows) {
            Object[] row=(Object[])item;
            layers.put((String)row[0],json.readValue((String)row[1],new TypeReference<Map<String,Object>>() {}));
            revision=Math.max(revision,((Number)row[2]).longValue());
        }
        return EffectiveTriggerPolicy.resolve(revision,layers.getOrDefault("PLATFORM",Map.of()),
                layers.getOrDefault("WORKSPACE",Map.of()),layers.getOrDefault("REPOSITORY",Map.of()));
    }
}
