package com.livingdocs.document.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.livingdocs.document.client.S01FreshApprovalAuthorizationClient;
import com.livingdocs.document.dto.request.ApprovalAssignmentRequest;
import com.livingdocs.document.dto.request.VersionExportRequest;
import com.livingdocs.document.dto.response.ApprovalAssignmentView;
import com.livingdocs.document.dto.response.VersionExportPage;
import com.livingdocs.document.dto.response.VersionExportView;
import com.livingdocs.document.entity.ApprovalAssignmentEntity;
import com.livingdocs.document.entity.VersionExportEntity;
import com.livingdocs.document.exception.InsufficientApprovalScopeException;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.exception.ReviewRevisionConflictException;
import com.livingdocs.document.model.AuthorizationDecision;
import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.GovernanceChainPolicy;
import com.livingdocs.document.model.ReviewStage;
import com.livingdocs.document.repository.ApprovalAssignmentJpaRepository;
import com.livingdocs.document.repository.DocumentVersionRepository;
import com.livingdocs.document.repository.VersionExportJpaRepository;
import com.livingdocs.document.security.ActorContext;
import com.livingdocs.document.service.impl.ApprovalAssignmentServiceImpl;
import com.livingdocs.document.service.impl.VersionExportServiceImpl;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Chain test for API-126 -> (API-124 decision, API-127 publish: simulated by moving the version state)
 * -> API-128 export -> API-129 history. Repositories and S01 are mocked; no Spring context or Docker needed.
 */
class ApprovalExportChainTest {
    private static final String ACTION = "DOCUMENT_FINAL_APPROVE";

    private final UUID tenant = UUID.randomUUID();
    private final UUID workspace = UUID.randomUUID();
    private final UUID repository = UUID.randomUUID();
    private final UUID versionId = UUID.randomUUID();
    private final UUID managerA = UUID.randomUUID();
    private final UUID managerB = UUID.randomUUID();
    private final UUID managerC = UUID.randomUUID();

    private final AtomicReference<DocumentVersion> version = new AtomicReference<>();
    private final AtomicReference<ApprovalAssignmentEntity> storedAssignment = new AtomicReference<>();
    private final List<VersionExportEntity> storedExports = new ArrayList<>();

    private DocumentVersionRepository versions;
    private ApprovalAssignmentJpaRepository assignmentRepo;
    private VersionExportJpaRepository exportRepo;
    private S01FreshApprovalAuthorizationClient freshAuth;
    private ApprovalAssignmentServiceImpl assignmentService;
    private VersionExportServiceImpl exportService;
    private ActorContext managerAContext;

    @BeforeEach
    void setUp() {
        version.set(version(DocumentState.IN_REVIEW, ReviewStage.MANAGER_APPROVAL, repository));
        storedAssignment.set(null);
        storedExports.clear();

        versions = mock(DocumentVersionRepository.class);
        when(versions.find(eq(versionId), eq(tenant), anyBoolean()))
                .thenAnswer(inv -> Optional.of(version.get()));

        assignmentRepo = mock(ApprovalAssignmentJpaRepository.class);
        when(assignmentRepo.findFirstByTenantIdAndDocumentVersionIdAndStatus(any(), any(), any()))
                .thenAnswer(inv -> Optional.ofNullable(storedAssignment.get())
                        .filter(a -> ApprovalAssignmentEntity.ACTIVE.equals(a.getStatus())));
        when(assignmentRepo.saveAndFlush(any(ApprovalAssignmentEntity.class))).thenAnswer(inv -> {
            ApprovalAssignmentEntity saved = inv.getArgument(0);
            storedAssignment.set(saved);
            return saved;
        });

        exportRepo = mock(VersionExportJpaRepository.class);
        when(exportRepo.findFirstByTenantIdAndDocumentVersionIdAndRequestedByIdentityIdAndIdempotencyKey(
                any(), any(), any(), any())).thenAnswer(inv -> {
            UUID requester = inv.getArgument(2);
            String key = inv.getArgument(3);
            return storedExports.stream()
                    .filter(e -> e.getRequestedByIdentityId().equals(requester)
                            && e.getIdempotencyKey().equals(key))
                    .findFirst();
        });
        when(exportRepo.saveAndFlush(any(VersionExportEntity.class))).thenAnswer(inv -> {
            VersionExportEntity saved = inv.getArgument(0);
            storedExports.add(saved);
            return saved;
        });
        when(exportRepo.findByTenantIdAndDocumentVersionIdOrderByCreatedAtDescIdDesc(any(), any(), any()))
                .thenAnswer(inv -> new PageImpl<>(List.copyOf(storedExports)));

        freshAuth = mock(S01FreshApprovalAuthorizationClient.class);
        when(freshAuth.requireAllowed(any(DocumentVersion.class), anyString(), anyString())).thenAnswer(inv -> {
            DocumentVersion v = inv.getArgument(0);
            return new AuthorizationDecision(UUID.randomUUID(), ACTION, v.tenantId(), v.workspaceId(),
                    v.repositoryConnectionId(), v.revision(), Instant.now());
        });

        var policy = new GovernanceChainPolicy();
        var transactions = mock(PlatformTransactionManager.class);
        assignmentService = new ApprovalAssignmentServiceImpl(versions, assignmentRepo, freshAuth, policy, transactions);
        exportService = new VersionExportServiceImpl(versions, exportRepo, freshAuth, policy, transactions);

        managerAContext = actor(managerA, workspace, repository);
    }

    @Test
    void chainRunsAssignDecisionPublishExportAndHistoryInOrder() {
        // API-126: Manager A hands final approval to Manager B while the version waits at MANAGER_APPROVAL.
        ApprovalAssignmentView assigned = assignmentService.assign(versionId,
                new ApprovalAssignmentRequest(managerB, "Out of office"), managerAContext, "token", "corr-126");
        assertThat(assigned.status()).isEqualTo(ApprovalAssignmentEntity.ACTIVE);
        assertThat(assigned.assigneeIdentityId()).isEqualTo(managerB);
        assertThat(assigned.assignedByIdentityId()).isEqualTo(managerA);
        // Assignment must not move the version or bump its revision.
        verify(versions, never()).update(any(), any());

        // API-124 (final approve) and API-127 (publish) are existing endpoints; their effect is simulated here.
        version.set(version(DocumentState.PUBLISHED, null, repository));

        // API-128: controlled export of the published version.
        VersionExportView queued = exportService.requestExport(versionId, new VersionExportRequest("release/v1"),
                "export-key-1", managerAContext, "token", "corr-128");
        assertThat(queued.status()).isEqualTo(VersionExportEntity.QUEUED);
        assertThat(queued.targetBranch()).isEqualTo("release/v1");
        assertThat(queued.repositoryConnectionId()).isEqualTo(repository);

        // API-129: history lists the queued export.
        VersionExportPage history = exportService.history(versionId, 0, 20, managerAContext);
        assertThat(history.items()).extracting(VersionExportView::exportId).containsExactly(queued.exportId());
        assertThat(history.totalElements()).isEqualTo(1L);
    }

    @Test
    void reassignmentSupersedesPreviousActiveAssignment() {
        assignmentService.assign(versionId, new ApprovalAssignmentRequest(managerB, null), managerAContext, "t", "c1");
        ApprovalAssignmentEntity first = storedAssignment.get();

        ApprovalAssignmentView second = assignmentService.assign(versionId,
                new ApprovalAssignmentRequest(managerC, "Reassigned"), managerAContext, "t", "c2");

        assertThat(first.getStatus()).isEqualTo(ApprovalAssignmentEntity.SUPERSEDED);
        assertThat(storedAssignment.get().getAssigneeIdentityId()).isEqualTo(managerC);
        assertThat(second.assigneeIdentityId()).isEqualTo(managerC);
    }

    @Test
    void assignmentRejectedOnceFinalDecisionMovedVersionPastManagerApproval() {
        version.set(version(DocumentState.APPROVED, ReviewStage.MANAGER_APPROVAL, repository));

        assertThatThrownBy(() -> assignmentService.assign(versionId,
                new ApprovalAssignmentRequest(managerB, null), managerAContext, "t", "c"))
                .isInstanceOf(ReviewRequestException.class);
        verify(assignmentRepo, never()).saveAndFlush(any());
    }

    @Test
    void selfAssignmentRejected() {
        assertThatThrownBy(() -> assignmentService.assign(versionId,
                new ApprovalAssignmentRequest(managerA, null), managerAContext, "t", "c"))
                .isInstanceOf(ReviewRequestException.class);
        verify(assignmentRepo, never()).saveAndFlush(any());
    }

    @Test
    void actorWithoutWorkspaceGrantIsForbiddenBeforeAnyWrite() {
        var otherWorkspaceActor = actor(managerA, UUID.randomUUID(), repository);

        assertThatThrownBy(() -> assignmentService.assign(versionId,
                new ApprovalAssignmentRequest(managerB, null), otherWorkspaceActor, "t", "c"))
                .isInstanceOf(InsufficientApprovalScopeException.class);
        verify(freshAuth, never()).requireAllowed(any(), anyString(), anyString());
        verify(assignmentRepo, never()).saveAndFlush(any());
    }

    @Test
    void freshS01DecisionForAnotherVersionScopeIsRejected() {
        when(freshAuth.requireAllowed(any(DocumentVersion.class), anyString(), anyString())).thenReturn(
                new AuthorizationDecision(UUID.randomUUID(), ACTION, UUID.randomUUID(), workspace, repository, 3,
                        Instant.now()));

        assertThatThrownBy(() -> assignmentService.assign(versionId,
                new ApprovalAssignmentRequest(managerB, null), managerAContext, "t", "c"))
                .isInstanceOf(ReviewRevisionConflictException.class);
        verify(assignmentRepo, never()).saveAndFlush(any());
    }

    @Test
    void exportRejectedBeforePublish() {
        version.set(version(DocumentState.APPROVED, null, repository));

        assertThatThrownBy(() -> exportService.requestExport(versionId, new VersionExportRequest("main"),
                "k-1", managerAContext, "t", "c"))
                .isInstanceOf(ReviewRequestException.class);
        verify(exportRepo, never()).saveAndFlush(any());
    }

    @Test
    void exportRejectedWhenVersionHasNoConnectedRepository() {
        version.set(version(DocumentState.PUBLISHED, null, null));

        assertThatThrownBy(() -> exportService.requestExport(versionId, new VersionExportRequest("main"),
                "k-1", managerAContext, "t", "c"))
                .isInstanceOf(ReviewRequestException.class);
        verify(exportRepo, never()).saveAndFlush(any());
    }

    @Test
    void sameIdempotencyKeyReplaysOriginalJobWithoutSecondWrite() {
        version.set(version(DocumentState.PUBLISHED, null, repository));

        var first = exportService.requestExport(versionId, new VersionExportRequest("main"),
                "k-replay", managerAContext, "t", "c1");
        var replay = exportService.requestExport(versionId, new VersionExportRequest("main"),
                "k-replay", managerAContext, "t", "c2");

        assertThat(replay.exportId()).isEqualTo(first.exportId());
        verify(exportRepo, times(1)).saveAndFlush(any(VersionExportEntity.class));
    }

    @Test
    void sameIdempotencyKeyWithDifferentPayloadConflicts() {
        version.set(version(DocumentState.PUBLISHED, null, repository));
        exportService.requestExport(versionId, new VersionExportRequest("main"), "k-2", managerAContext, "t", "c1");

        assertThatThrownBy(() -> exportService.requestExport(versionId, new VersionExportRequest("release/v2"),
                "k-2", managerAContext, "t", "c2"))
                .isInstanceOf(ReviewRequestException.class);
        verify(exportRepo, times(1)).saveAndFlush(any(VersionExportEntity.class));
    }

    @Test
    void missingIdempotencyKeyRejected() {
        version.set(version(DocumentState.PUBLISHED, null, repository));

        assertThatThrownBy(() -> exportService.requestExport(versionId, new VersionExportRequest("main"),
                null, managerAContext, "t", "c"))
                .isInstanceOf(ReviewRequestException.class);
        verify(exportRepo, never()).saveAndFlush(any());
    }

    @Test
    void invalidTargetBranchRejectedInServiceToo() {
        version.set(version(DocumentState.PUBLISHED, null, repository));

        assertThatThrownBy(() -> exportService.requestExport(versionId, new VersionExportRequest("../etc"),
                "k-3", managerAContext, "t", "c"))
                .isInstanceOf(ReviewRequestException.class);
        verify(exportRepo, never()).saveAndFlush(any());
    }

    @Test
    void branchValidationAndFingerprintAreStable() {
        assertThat(GovernanceChainPolicy.isValidBranch("release/v1.2_rc-1")).isTrue();
        assertThat(GovernanceChainPolicy.isValidBranch("feature/a..b")).isFalse();
        assertThat(GovernanceChainPolicy.isValidBranch("has space")).isFalse();
        assertThat(GovernanceChainPolicy.isValidBranch(null)).isFalse();

        String a = GovernanceChainPolicy.fingerprint(versionId, "main");
        assertThat(a).hasSize(64).isEqualTo(GovernanceChainPolicy.fingerprint(versionId, "main"));
        assertThat(a).isNotEqualTo(GovernanceChainPolicy.fingerprint(versionId, "dev"));
    }

    private ActorContext actor(UUID identityId, UUID workspaceId, UUID repositoryId) {
        var grant = new ActorContext.WorkspaceGrant(workspaceId, Set.of("MANAGER"),
                repositoryId == null ? Set.of() : Set.of(repositoryId));
        return new ActorContext(identityId, tenant, Set.of(grant));
    }

    private DocumentVersion version(DocumentState state, ReviewStage stage, UUID repositoryId) {
        return new DocumentVersion(versionId, tenant, UUID.randomUUID(), workspace, repositoryId, "a".repeat(40),
                state, stage, 3);
    }
}
