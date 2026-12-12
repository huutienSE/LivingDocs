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
        com.livingdocs.model.GitHubAuthorizationDeadline.check();
        em.createNativeQuery("select set_config('app.tenant_id', :tenant, true), set_config('statement_timeout','1500ms',true), set_config('lock_timeout','1000ms',true)")
                .setParameter("tenant", tenant.toString()).getSingleResult();
    }

    private Snapshot snapshot(UUID tenant, UUID id) {
        var rows = em.createNativeQuery("""
                select r.workspace_id, r.default_branch, concat('v1:',r.config_revision,':',g.config_revision),
                       r.external_repo_id, g.external_installation_ref, g.credential_ref,
                       case when r.binding_parent_revision = g.config_revision then r.binding_revision else 0 end,
                       r.github_connection_id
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
                (String)r[3], (String)r[4], (String)r[5], ((Number)r[6]).longValue(), (UUID)r[7]);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Snapshot replace(UUID tenant, UUID repository, String expected, List<String> desired, UUID actor, String correlation) {
        bind(tenant);
        var parent = em.createNativeQuery("select github_connection_id from repository.repository_connections where tenant_id=:tenant and repository_connection_id=:id")
                .setParameter("tenant",tenant).setParameter("id",repository).getResultList();
        if (parent.isEmpty()) throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND);
        em.createNativeQuery("select github_connection_id from repository.github_connections where tenant_id=:tenant and github_connection_id=:id for update")
                .setParameter("tenant",tenant).setParameter("id",parent.getFirst()).getSingleResult();
        Object lockedParent = em.createNativeQuery("select github_connection_id from repository.repository_connections where tenant_id=:tenant and repository_connection_id=:id for update")
                .setParameter("tenant",tenant).setParameter("id",repository).getSingleResult();
        if (!parent.getFirst().equals(lockedParent)) throw new RepositoryConnectionException(RepositoryConnectionError.CONFIG_CHANGED);
        Snapshot before = snapshot(tenant, repository);
        com.livingdocs.model.GitHubAuthorizationDeadline.check();
        if (before.trackedBranches().equals(desired)) return before;
        if (!before.configRevision().equals(expected)) throw new RepositoryConnectionException(RepositoryConnectionError.CONFIG_CHANGED);
        for (String ref : before.trackedBranches()) {
            if (!desired.contains(ref)) em.createNativeQuery("update repository.tracked_branches set active=false where tenant_id=:tenant and repository_connection_id=:id and ref_name=:ref and active=true")
                    .setParameter("tenant",tenant).setParameter("id",repository).setParameter("ref",ref).executeUpdate();
        }
        for (String ref : desired) {
            if (!before.trackedBranches().contains(ref)) em.createNativeQuery("""
                    insert into repository.tracked_branches(tenant_id,repository_connection_id,ref_name,active)
                    values (:tenant,:id,:ref,true) on conflict (tenant_id,repository_connection_id,ref_name)
                    do update set active=true where not repository.tracked_branches.active
                    """).setParameter("tenant",tenant).setParameter("id",repository).setParameter("ref",ref).executeUpdate();
        }
        Snapshot after = snapshot(tenant, repository);
        var json = new tools.jackson.databind.json.JsonMapper();
        em.createNativeQuery("""
                insert into repository.repository_connection_audits
                    (tenant_id,workspace_id,actor_identity_id,action,github_connection_id,repository_connection_id,
                     external_installation_ref,external_repo_id,outcome,correlation_id,before_refs,after_refs,config_revision_before,config_revision_after)
                values (:tenant,:workspace,:actor,'TRACKED_BRANCH_CONFIGURE',:github,:id,:installation,:external,'UPDATED',:correlation,
                        cast(:before as jsonb),cast(:after as jsonb),:oldRevision,:newRevision)
                """).setParameter("tenant",tenant).setParameter("workspace",before.workspaceId()).setParameter("actor",actor)
                .setParameter("github",lockedParent).setParameter("id",repository).setParameter("installation",before.installationRef())
                .setParameter("external",before.externalRepoId()).setParameter("correlation",correlation)
                .setParameter("before",json.writeValueAsString(before.trackedBranches())).setParameter("after",json.writeValueAsString(desired))
                .setParameter("oldRevision",before.configRevision()).setParameter("newRevision",after.configRevision()).executeUpdate();
        com.livingdocs.model.GitHubAuthorizationDeadline.check();
        return after;
    }

    public record Snapshot(UUID tenantId, UUID workspaceId, UUID repositoryConnectionId, String defaultBranch,
                           List<String> trackedBranches, String configRevision, String externalRepoId,
                           String installationRef, String credentialRef, long bindingRevision,
                           UUID githubConnectionId) {
        public Snapshot(UUID tenantId, UUID workspaceId, UUID repositoryConnectionId, String defaultBranch,
                        List<String> trackedBranches, String configRevision, String externalRepoId,
                        String installationRef, String credentialRef, long bindingRevision) {
            this(tenantId, workspaceId, repositoryConnectionId, defaultBranch, trackedBranches, configRevision,
                    externalRepoId, installationRef, credentialRef, bindingRevision, null);
        }

        @Override public String toString() { return "TrackedBranchSnapshot["+repositoryConnectionId+"]"; }
    }
}
