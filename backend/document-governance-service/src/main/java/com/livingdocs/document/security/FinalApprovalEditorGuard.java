package com.livingdocs.document.security;

import com.livingdocs.document.repository.DocumentContentRevisionJpaRepository;
import com.livingdocs.document.exception.StaffEditException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.*;

/** Editor-only part of No Self Final Approval. Manager consumer must also enforce creator and other guards. */
@Component @RequiredArgsConstructor @Transactional(propagation=Propagation.MANDATORY)
public class FinalApprovalEditorGuard {
    private final DocumentContentRevisionJpaRepository contents;
    public void requireNotEditor(UUID tenantId,UUID versionId,UUID identityId){
        if(contents.existsByTenantIdAndVersionIdAndEditorIdentityId(tenantId,versionId,identityId))throw StaffEditException.selfApproval();
        if(contents.findByTenantIdAndVersionIdOrderByRevisionNoAsc(tenantId,versionId).stream().anyMatch(revision ->
                identityId.equals(revision.getInitiatedByIdentityId()) || revision.getHumanContributors().contains(identityId)))
            throw StaffEditException.selfApproval();
    }
}
