package com.livingdocs.repository;

import jakarta.persistence.EntityManager;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.*;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectionError;

/** Short tenant snapshots; provider network calls belong outside this store. */
@Repository @RequiredArgsConstructor
public class TrackedBranchStore {
    private final EntityManager em;

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public Snapshot read(UUID tenant, UUID repository) {
        bind(tenant);
        return snapshot(tenant, repository);
    }

    private void bind(UUID tenant) {
        em.createNativeQuery("select set_config('app.tenant_id', :tenant, true), set_config('statement_timeout','1500ms',true), set_config('lock_timeout','1000ms',true)")
                .setParameter("tenant", tenant.toString()).getSingleResult();
    }

    private Snapshot snapshot(UUID tenant, UUID id) {
        var rows = em.createNativeQuery("""
                select r.workspace_id, r.default_branch, concat('v1:',r.config_revision,':',g.config_revision),
                       r.external_repo_id, g.external_installation_ref, g.credential_ref,
                       case when r.binding_parent_revision = g.config_revision then r.binding_revision else 0 end
                from repository.repository_connections r join repository.github_connections g
                  on g.tenant_id=r.tenant_id and g.github_connection_id=r.github_connection_id
                where r.tenant_id=:tenant and r.repository_connection_id=:id
                  and r.status='ACTIVE' and g.status in ('CONNECTED','ACTIVE')
                """).setParameter("tenant", tenant).setParameter("id", id).getResultList();
        if (rows.isEmpty()) throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND);
        Object[] r = (Object[]) rows.getFirst();
        @SuppressWarnings("unchecked")
        List<String> refs = em.createNativeQuery("""
                select ref_name from repository.tracked_branches where tenant_id=:tenant
                and repository_connection_id=:id and active=true order by ref_name collate "C"
                """, String.class).setParameter("tenant", tenant).setParameter("id", id).getResultList();
        return new Snapshot(tenant, (UUID)r[0], id, (String)r[1], List.copyOf(refs), (String)r[2],
                (String)r[3], (String)r[4], (String)r[5], ((Number)r[6]).longValue());
    }

    public record Snapshot(UUID tenantId, UUID workspaceId, UUID repositoryConnectionId, String defaultBranch,
                           List<String> trackedBranches, String configRevision, String externalRepoId,
                           String installationRef, String credentialRef, long bindingRevision) {
        @Override public String toString() { return "TrackedBranchSnapshot["+repositoryConnectionId+"]"; }
    }
}
