package com.livingdocs.document.approval;

import static org.assertj.core.api.Assertions.assertThat;

import com.livingdocs.document.mapper.ApprovalQueryMapper;
import com.livingdocs.document.model.ApprovalContext;
import com.livingdocs.document.model.ApprovalQueueItem;
import com.livingdocs.document.model.ApprovalQueuePage;
import com.livingdocs.document.model.DocumentState;
import com.livingdocs.document.model.ReviewStage;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

/** Model -> JSON DTO mapping for API-122/123; unknown values stay null, nothing is invented. */
class ApprovalQueryMapperTest {
    final ApprovalQueryMapper mapper = Mappers.getMapper(ApprovalQueryMapper.class);
    final Instant passed = Instant.parse("2026-12-04T01:02:03Z");

    @Test
    void queuePageKeepsPagingAndEveryItemField() {
        UUID document = UUID.randomUUID(), version = UUID.randomUUID(), workspace = UUID.randomUUID(), repo = UUID.randomUUID();
        var item = new ApprovalQueueItem(document, version, "Release notes", 3, workspace, repo, "abc123", 5,
                DocumentState.IN_REVIEW, ReviewStage.MANAGER_APPROVAL, passed);

        var response = mapper.toResponse(ApprovalQueuePage.of(List.of(item), 1, 2, 3));

        assertThat(response.getPage()).isEqualTo(1);
        assertThat(response.getSize()).isEqualTo(2);
        assertThat(response.getTotalElements()).isEqualTo(3);
        assertThat(response.getTotalPages()).isEqualTo(2);
        var mapped = response.getItems().getFirst();
        assertThat(mapped.getDocumentId()).isEqualTo(document);
        assertThat(mapped.getVersionId()).isEqualTo(version);
        assertThat(mapped.getDocumentTitle()).isEqualTo("Release notes");
        assertThat(mapped.getVersionNo()).isEqualTo(3);
        assertThat(mapped.getWorkspaceId()).isEqualTo(workspace);
        assertThat(mapped.getRepositoryConnectionId()).isEqualTo(repo);
        assertThat(mapped.getSourceSha()).isEqualTo("abc123");
        assertThat(mapped.getRevision()).isEqualTo(5);
        assertThat(mapped.getState()).isEqualTo(DocumentState.IN_REVIEW);
        assertThat(mapped.getReviewStage()).isEqualTo(ReviewStage.MANAGER_APPROVAL);
        assertThat(mapped.getStaffPassedAt()).isEqualTo(passed);
    }

    @Test
    void emptyQueueMapsToEmptyItemsNotNull() {
        var response = mapper.toResponse(ApprovalQueuePage.of(List.of(), 0, 20, 0));
        assertThat(response.getItems()).isEmpty();
        assertThat(response.getTotalPages()).isZero();
    }

    @Test
    void contextMapsHistoryEvidenceAndSourceBinding() {
        UUID version = UUID.randomUUID(), repo = UUID.randomUUID(), staff = UUID.randomUUID(), manager = UUID.randomUUID();
        var binding = new ApprovalContext.SourceBinding(repo, "BRANCH", "main", "head-sha", "cmp-sha", "v1:1:1", passed);
        var context = new ApprovalContext(
                new ApprovalContext.Version(UUID.randomUUID(), version, DocumentState.IN_REVIEW, ReviewStage.MANAGER_APPROVAL, 4, binding),
                "Guide", 2, UUID.randomUUID(), true,
                new ApprovalContext.Content(4, "s3://content/4", staff, passed),
                List.of(new ApprovalContext.StaffDecision(UUID.randomUUID(), 1, "PASS", staff, null, passed)),
                List.of(new ApprovalContext.ManagerDecision(UUID.randomUUID(), 1, "RETURN_TO_STAFF", manager, "Fix links", passed)),
                List.of(new ApprovalContext.Evidence(UUID.randomUUID(), "SOURCE", "git://x", null, passed)));

        var response = mapper.toResponse(context);

        assertThat(response.getVersion().getVersionId()).isEqualTo(version);
        assertThat(response.getVersion().getRevision()).isEqualTo(4);
        assertThat(response.getVersion().getSourceBinding().getRepositoryConnectionId()).isEqualTo(repo);
        assertThat(response.getVersion().getSourceBinding().getHeadSha()).isEqualTo("head-sha");
        assertThat(response.isAwaitingManagerDecision()).isTrue();
        assertThat(response.getCurrentContent().getRevisionNo()).isEqualTo(4);
        assertThat(response.getStaffDecisions()).singleElement().satisfies(d -> {
            assertThat(d.getDecision()).isEqualTo("PASS");
            assertThat(d.getReason()).isNull();
        });
        assertThat(response.getApprovalDecisions()).singleElement().satisfies(d -> {
            assertThat(d.getDecision()).isEqualTo("RETURN_TO_STAFF");
            assertThat(d.getApproverIdentityId()).isEqualTo(manager);
        });
        assertThat(response.getEvidence()).singleElement().satisfies(e -> assertThat(e.getArtifactRef()).isNull());
    }

    @Test
    void repositoryFreeVersionWithoutContentKeepsNulls() {
        var context = new ApprovalContext(
                new ApprovalContext.Version(UUID.randomUUID(), UUID.randomUUID(), DocumentState.DRAFT, null, 1, null),
                "Draft", 1, UUID.randomUUID(), false, null, List.of(), List.of(), List.of());

        var response = mapper.toResponse(context);

        assertThat(response.getVersion().getSourceBinding()).isNull();
        assertThat(response.getVersion().getReviewStage()).isNull();
        assertThat(response.getCurrentContent()).isNull();
        assertThat(response.isAwaitingManagerDecision()).isFalse();
        assertThat(response.getStaffDecisions()).isEmpty();
        assertThat(response.getApprovalDecisions()).isEmpty();
        assertThat(response.getEvidence()).isEmpty();
    }
}
