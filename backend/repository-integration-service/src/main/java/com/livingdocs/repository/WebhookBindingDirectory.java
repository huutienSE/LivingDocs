package com.livingdocs.repository;

import jakarta.persistence.EntityManager;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;

@Repository @RequiredArgsConstructor
public class WebhookBindingDirectory {
    private final EntityManager em;
    @Transactional(propagation=Propagation.REQUIRES_NEW, readOnly=true, timeout=2)
    public List<Binding> lookup(String installation, String repository) {
        var rows=em.createNativeQuery("""
                select tenant_id,workspace_id,repository_connection_id from repository.webhook_binding_directory
                where external_installation_ref=:installation and external_repo_id=:repository
                order by tenant_id,repository_connection_id limit 1001
                """).setParameter("installation",installation).setParameter("repository",repository).getResultList();
        if (rows.size()>1000) throw new IllegalStateException("Webhook fanout exceeds bound");
        return rows.stream().map(row->{Object[] r=(Object[])row;return new Binding((UUID)r[0],(UUID)r[1],(UUID)r[2]);}).toList();
    }
    public record Binding(UUID tenant,UUID workspace,UUID repository) {}
}
