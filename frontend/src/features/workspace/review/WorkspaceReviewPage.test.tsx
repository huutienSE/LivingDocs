import { act, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, useNavigate, type NavigateFunction } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import type { AccessContext } from "@/api/authApi";
import * as authoringApi from "@/api/authoringApi";
import { ApiProblemError } from "@/api/client/problem";
import * as githubIntegrationApi from "@/api/githubIntegrationApi";
import * as reviewApi from "@/api/reviewApi";
import { AppProviders } from "@/app/App";
import { AppRoutes } from "@/app/router";
import { clearSession } from "@/auth/session";

const STAFF_ID = "88888888-8888-4888-8888-888888888888";
const TENANT_ID = "22222222-2222-4222-8222-222222222222";
const WS_ID = "33333333-3333-4333-8333-333333333333";
const OTHER_WS_ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const DOC_ID = "66666666-6666-4666-8666-666666666666";
const VER_ID = "77777777-7777-4777-8777-777777777777";
const EV_ID = "99999999-9999-4999-8999-999999999999";

function NavCapture({ onReady }: { onReady: (navigate: NavigateFunction) => void }) {
  const navigate = useNavigate();
  onReady(navigate);
  return null;
}

async function signInReviewer(
  permissions = ["WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_STAFF_REVIEW"],
  roles = ["STAFF"],
  extraGrants: AccessContext["workspaceGrants"] = [],
  initialEntries?: string[],
) {
  const ctx: AccessContext = {
    identityId: STAFF_ID,
    tenantId: TENANT_ID,
    authzRevision: 1,
    evaluatedAt: "2026-12-05T03:00:00Z",
    tenantRoles: [],
    tenantPermissions: [],
    workspaceGrants: [
      {
        workspaceId: WS_ID,
        roles,
        permissions,
        repositoryIds: permissions.includes("DOCUMENT_READ") ? ["repo-1"] : [],
        repositoryGrantStatuses: [],
      },
      ...extraGrants,
    ],
  };

  vi.spyOn(authApi, "loginWithPassword").mockResolvedValue({
    accessToken: "jwt-staff",
    tokenType: "Bearer",
    expiresIn: 900,
  });
  vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(ctx);

  let captureNavigate: NavigateFunction | null = null;
  render(
    <AppProviders>
      <MemoryRouter initialEntries={["/login"]}>
        <NavCapture
          onReady={(nav) => {
            captureNavigate = nav;
          }}
        />
        <AppRoutes />
      </MemoryRouter>
    </AppProviders>,
  );

  const user = userEvent.setup();
  await user.type(screen.getByLabelText("Email"), "staff@livingdocs.io");
  await user.type(screen.getByLabelText("Password"), "ValidPassword-1234");
  await user.click(screen.getByRole("button", { name: "Sign in" }));

  await screen.findByText("Workspace Overview");
  if (initialEntries?.[0]) {
    const deepLink = initialEntries[0];
    await act(async () => {
      captureNavigate?.(deepLink);
    });
  } else {
    await user.click(screen.getByRole("link", { name: "Staff Review" }));
  }
  return user;
}

describe("WorkspaceReviewPage", () => {
  afterEach(() => {
    clearSession();
    vi.restoreAllMocks();
  });

  it("loads queue, validates Markdown/evidence guards, applies minor edit, and records PASS decision", async () => {
    let revision = 3;
    let contentRevisionNo = 2;
    let stage: "STAFF_REVIEW" | "MANAGER_APPROVAL" = "STAFF_REVIEW";
    let bodyText = "This endpoint uses teh legacy token header.";

    vi.spyOn(reviewApi, "listReviewQueue").mockResolvedValue({
      items: [
        {
          versionId: VER_ID,
          documentId: DOC_ID,
          documentTitle: "Gateway Auth Guide",
          versionNo: 1,
          state: "IN_REVIEW",
          reviewStage: "STAFF_REVIEW",
          workspaceId: WS_ID,
          repositoryConnectionId: null,
          templateId: null,
          templateVersionId: null,
          sourceSha: "c".repeat(40),
          driftSeverity: "MEDIUM",
          submittedAt: "2026-12-05T03:10:00Z",
          submittedBy: STAFF_ID,
        },
      ],
      page: 0,
      size: 20,
      totalElements: 1,
    });

    vi.spyOn(reviewApi, "getReviewContext").mockImplementation(async () => ({
      etag: `"${VER_ID}:${revision}:ctx"`,
      data: {
        version: {
          documentId: DOC_ID,
          versionId: VER_ID,
          state: "IN_REVIEW",
          reviewStage: stage,
          revision,
          sourceBinding: {
            repositoryConnectionId: "repo-1",
            targetKind: "TRACKED_BRANCH",
            targetRef: "refs/heads/main",
            headSha: "c".repeat(40),
            comparisonSha: null,
            configRevision: null,
            capturedAt: "2026-12-05T03:10:00Z",
          },
        },
        documentTitle: "Gateway Auth Guide",
        versionNo: 1,
        content: bodyText,
        contentFormat: "MARKDOWN",
        contentRef: null,
        contentRevisionNo,
        submittedBy: STAFF_ID,
        submittedAt: "2026-12-05T03:10:00Z",
        reviewRound: 0,
        template: null,
        baseline: null,
        evidence: [
          {
            ref: EV_ID,
            kind: "MANUAL_DRAFT_CODE_COMMIT",
            sourceRef: "refs/heads/main",
            artifactRef: null,
            attachedAt: "2026-12-05T03:10:00Z",
          },
        ],
      },
    }));

    vi.spyOn(reviewApi, "listReviewComments").mockResolvedValue({
      versionId: VER_ID,
      items: [],
      page: 0,
      size: 50,
      totalElements: 0,
    });

    vi.spyOn(reviewApi, "listReviewHistory").mockResolvedValue({
      versionId: VER_ID,
      documentId: DOC_ID,
      state: "IN_REVIEW",
      reviewStage: stage,
      revision,
      items: [],
      page: 0,
      size: 50,
      totalElements: 0,
    });

    const commentSpy = vi.spyOn(reviewApi, "createReviewComment").mockResolvedValue({
      id: "comment-1",
      versionId: VER_ID,
      actorIdentityId: STAFF_ID,
      sectionRef: "Authentication",
      message: "Clarify header expiration behavior.",
      createdAt: "2026-12-05T03:15:00Z",
    });

    const editSpy = vi.spyOn(reviewApi, "applyStaffMinorEdit").mockImplementation(async () => {
      revision = 4;
      contentRevisionNo = 3;
      bodyText = "This endpoint uses the legacy token header.";
      return {
        etag: `"${VER_ID}:4"`,
        data: {
          documentId: DOC_ID,
          versionId: VER_ID,
          state: "IN_REVIEW",
          reviewStage: "STAFF_REVIEW",
          revision: 4,
          sourceBinding: null,
        },
      };
    });

    const decisionSpy = vi
      .spyOn(reviewApi, "recordStaffDecision")
      .mockImplementation(async () => {
        revision = 5;
        stage = "MANAGER_APPROVAL";
        return {
          etag: `"${VER_ID}:5"`,
          data: {
            documentId: DOC_ID,
            versionId: VER_ID,
            state: "IN_REVIEW",
            reviewStage: "MANAGER_APPROVAL",
            revision: 5,
            sourceBinding: null,
          },
        };
      });

    vi.spyOn(githubIntegrationApi, "getRepositoryCommit").mockResolvedValue({
      repositoryConnectionId: "repo-1",
      sha: "c".repeat(40),
      shortSha: "ccccccc",
      messageHeadline: "feat: auth header",
      authorName: "Dev",
      authorLogin: "dev",
      committedAt: "2026-12-05T03:00:00Z",
      parentShas: [],
      additions: 1,
      deletions: 0,
      totalFiles: 0,
      filesTruncated: false,
      files: [],
    });

    const user = await signInReviewer();

    expect(await screen.findByText("Review Queue (1)")).toBeInTheDocument();
    // 2-column split-review defaults to Source Diff tab when sourceBinding exists; switch to Draft Content
    await user.click(await screen.findByRole("button", { name: "Draft Content" }));
    expect(await screen.findByText("Submitted Content")).toBeInTheDocument();

    // 1. Validate unchecking evidence on the right Evidence Verification card stays unchecked across refetch and blocks PASS
    const evidenceCheckbox = screen.getByRole("checkbox", { name: /refs\/heads\/main/i });
    expect(evidenceCheckbox).toBeChecked();
    await user.click(evidenceCheckbox);
    expect(evidenceCheckbox).not.toBeChecked();

    expect(screen.getByRole("button", { name: "Pass to Manager Approval" })).toBeDisabled();
    expect(
      screen.getByText("Select at least one evidence item to pass this review."),
    ).toBeInTheDocument();

    // Post comment triggers refetch; checkbox must remain visible & unchecked on the right pane
    await user.click(screen.getByRole("button", { name: "Comments" }));
    await user.type(screen.getByLabelText("Section (optional)"), "Authentication");
    await user.type(
      screen.getByLabelText("Feedback Comment"),
      "Clarify header expiration behavior.",
    );
    await user.click(screen.getByRole("button", { name: "Post Comment" }));

    expect(await screen.findByText("Review comment added.")).toBeInTheDocument();
    expect(commentSpy).toHaveBeenCalledWith(VER_ID, {
      sectionRef: "Authentication",
      message: "Clarify header expiration behavior.",
    });

    expect(evidenceCheckbox).not.toBeChecked();
    await user.click(evidenceCheckbox);
    expect(evidenceCheckbox).toBeChecked();

    // 2. Reject Markdown formatting chars and identical text client-side, then apply valid prose correction
    await user.click(screen.getByRole("button", { name: "Minor Prose Edit" }));
    await user.type(screen.getByLabelText("Exact Prose Phrase to Replace"), "**teh**");
    await user.type(screen.getByLabelText("Corrected Text"), "the");
    await user.type(screen.getByLabelText("Edit Reason"), "Fix");
    await user.click(screen.getByRole("button", { name: "Apply Prose Correction" }));
    expect(
      await screen.findByText("Use plain prose without line breaks or Markdown formatting characters."),
    ).toBeInTheDocument();
    expect(editSpy).not.toHaveBeenCalled();

    await user.clear(screen.getByLabelText("Exact Prose Phrase to Replace"));
    await user.type(screen.getByLabelText("Exact Prose Phrase to Replace"), "teh legacy");
    await user.clear(screen.getByLabelText("Corrected Text"));
    await user.type(screen.getByLabelText("Corrected Text"), "the legacy");
    await user.clear(screen.getByLabelText("Edit Reason"));
    await user.type(screen.getByLabelText("Edit Reason"), "Fix typo");
    await user.click(screen.getByRole("button", { name: "Apply Prose Correction" }));

    expect(await screen.findByText("Minor prose correction saved.")).toBeInTheDocument();
    expect(editSpy).toHaveBeenCalledWith(
      VER_ID,
      {
        baseContentRevisionNo: 2,
        corrections: [
          {
            startOffset: 19,
            endOffset: 29,
            expectedText: "teh legacy",
            replacementText: "the legacy",
          },
        ],
        reason: "Fix typo",
      },
      `"${VER_ID}:3:ctx"`,
    );

    // 3. Direct Return for Revision requires rationale, then Pass to Manager Approval succeeds with evidenceRefs
    await user.click(screen.getByRole("button", { name: "Return for Revision" }));
    expect(
      await screen.findByText("Explain what needs revision before returning this draft."),
    ).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Pass to Manager Approval" }));

    expect(
      await screen.findByText("Review passed and forwarded to Manager Approval."),
    ).toBeInTheDocument();
    expect(decisionSpy).toHaveBeenCalledWith(
      VER_ID,
      {
        decision: "PASS",
        feedback: null,
        evidenceRefs: [EV_ID],
      },
      `"${VER_ID}:4:ctx"`,
      expect.any(String),
    );
  }, 15_000);

  it("displays read-only review notice when DOCUMENT_STAFF_REVIEW permission is absent", async () => {
    vi.spyOn(reviewApi, "listReviewQueue").mockResolvedValue({
      items: [
        {
          versionId: VER_ID,
          documentId: DOC_ID,
          documentTitle: "Gateway Auth Guide",
          versionNo: 1,
          state: "IN_REVIEW",
          reviewStage: "STAFF_REVIEW",
          workspaceId: WS_ID,
          repositoryConnectionId: null,
          templateId: null,
          templateVersionId: null,
          sourceSha: "c".repeat(40),
          driftSeverity: "LOW",
          submittedAt: "2026-12-05T03:10:00Z",
          submittedBy: STAFF_ID,
        },
      ],
      page: 0,
      size: 20,
      totalElements: 1,
    });

    vi.spyOn(reviewApi, "getReviewContext").mockResolvedValue({
      etag: `"${VER_ID}:1:ctx"`,
      data: {
        version: {
          documentId: DOC_ID,
          versionId: VER_ID,
          state: "IN_REVIEW",
          reviewStage: "STAFF_REVIEW",
          revision: 1,
          sourceBinding: null,
        },
        documentTitle: "Gateway Auth Guide",
        versionNo: 1,
        content: "Sample prose",
        contentFormat: "MARKDOWN",
        contentRef: null,
        contentRevisionNo: 1,
        submittedBy: STAFF_ID,
        submittedAt: "2026-12-05T03:10:00Z",
        reviewRound: 0,
        template: null,
        baseline: null,
        evidence: [],
      },
    });

    await signInReviewer(["WORKSPACE_VIEW", "DOCUMENT_READ"]);

    expect(
      await screen.findByText(
        "You have read-only access for this review. Staff reviewer permissions are required to comment, edit prose, or record decisions.",
      ),
    ).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Pass Review" })).not.toBeInTheDocument();
  });

  it("displays clean product error when review access is denied (403 REVIEW_FORBIDDEN)", async () => {
    vi.spyOn(reviewApi, "listReviewQueue").mockRejectedValue(
      new ApiProblemError({ status: 403, code: "REVIEW_FORBIDDEN" }),
    );

    await signInReviewer();

    expect(
      await screen.findByText("You do not have reviewer permissions in this workspace."),
    ).toBeInTheDocument();
  });

  it("links Staff without document access to Repositories without querying the review queue", async () => {
    const listQueue = vi.spyOn(reviewApi, "listReviewQueue");
    const getContext = vi.spyOn(reviewApi, "getReviewContext");

    await signInReviewer(["WORKSPACE_VIEW"]);

    expect(screen.getByText("Repository access required")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "View repository access" }))
      .toHaveAttribute("href", `/workspaces/${WS_ID}/repositories`);
    expect(screen.queryByRole("button", { name: "Inspect" })).not.toBeInTheDocument();
    expect(listQueue).not.toHaveBeenCalled();
    expect(getContext).not.toHaveBeenCalled();
  });

  it("requires the Staff role even when a Developer can read documents", async () => {
    const listQueue = vi.spyOn(reviewApi, "listReviewQueue");

    await signInReviewer(["WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_AUTHOR"], ["DEVELOPER"]);

    expect(screen.getByText("Staff access required")).toBeInTheDocument();
    expect(listQueue).not.toHaveBeenCalled();
  });

  it("offers the all-workspace queue when only another workspace is readable", async () => {
    const listQueue = vi.spyOn(reviewApi, "listReviewQueue").mockResolvedValue({
      items: [], page: 0, size: 20, totalElements: 0,
    });
    const user = await signInReviewer(["WORKSPACE_VIEW"], ["STAFF"], [{
      workspaceId: OTHER_WS_ID,
      roles: ["STAFF"],
      permissions: ["WORKSPACE_VIEW", "DOCUMENT_READ"],
      repositoryIds: ["repo-2"],
      repositoryGrantStatuses: [],
    }]);

    expect(listQueue).not.toHaveBeenCalled();
    await user.click(screen.getByRole("button", { name: "Show all review workspaces" }));
    expect(await screen.findByText("No submitted versions waiting for review")).toBeInTheDocument();
    expect(listQueue).toHaveBeenCalledExactlyOnceWith({ page: 0, size: 20 });
  });

  it("inspects verified source file diff and baseline version diff in Staff Review", async () => {
    const COMMIT_SHA = "c".repeat(40);
    const BLOB_SHA = "d".repeat(40);

    vi.spyOn(reviewApi, "listReviewQueue").mockResolvedValue({
      items: [
        {
          versionId: VER_ID,
          documentId: DOC_ID,
          documentTitle: "Refunds Guide",
          versionNo: 2,
          state: "IN_REVIEW",
          reviewStage: "STAFF_REVIEW",
          workspaceId: WS_ID,
          repositoryConnectionId: "repo-1",
          templateId: null,
          templateVersionId: null,
          sourceSha: COMMIT_SHA,
          driftSeverity: "LOW",
          submittedAt: "2026-12-12T09:00:00Z",
          submittedBy: STAFF_ID,
        },
      ],
      page: 0,
      size: 20,
      totalElements: 1,
    });

    vi.spyOn(reviewApi, "getReviewContext").mockResolvedValue({
      etag: `"${VER_ID}:1:ctx"`,
      data: {
        version: {
          documentId: DOC_ID,
          versionId: VER_ID,
          state: "IN_REVIEW",
          reviewStage: "STAFF_REVIEW",
          revision: 1,
          sourceBinding: {
            repositoryConnectionId: "repo-1",
            targetKind: "TRACKED_BRANCH",
            targetRef: "refs/heads/main",
            headSha: COMMIT_SHA,
            comparisonSha: null,
            configRevision: "v1",
            capturedAt: "2026-12-12T09:00:00Z",
          },
        },
        documentTitle: "Refunds Guide",
        versionNo: 2,
        content: "# Refunds\nRequire X-Request-Key.",
        contentFormat: "MARKDOWN",
        contentRef: null,
        contentRevisionNo: 1,
        submittedBy: STAFF_ID,
        submittedAt: "2026-12-12T09:00:00Z",
        reviewRound: 0,
        template: null,
        baseline: {
          versionId: "12345678-1234-4123-8123-123456789012",
          versionNo: 1,
          state: "PUBLISHED",
          content: "# Refunds\nOptional header.",
          contentFormat: "MARKDOWN",
          contentRef: null,
          contentRevisionNo: 1,
          sourceSha: "a".repeat(40),
        },
        evidence: [
          {
            ref: EV_ID,
            kind: "MANUAL_DRAFT_SOURCE_FILE",
            sourceRef: `urn:livingdocs:s04:repository-connection:repo-1:commit:${COMMIT_SHA}:path:src%2FRefundController.java:blob:${BLOB_SHA}:symbol:createRefund`,
            artifactRef: null,
            attachedAt: "2026-12-12T09:00:00Z",
          },
        ],
      },
    });

    const commitSpy = vi.spyOn(githubIntegrationApi, "getRepositoryCommit").mockResolvedValue({
      repositoryConnectionId: "repo-1",
      sha: COMMIT_SHA,
      shortSha: COMMIT_SHA.slice(0, 7),
      messageHeadline: "feat: refunds header",
      authorName: "Alice",
      authorLogin: "alice",
      committedAt: "2026-12-12T09:00:00Z",
      parentShas: [],
      additions: 3,
      deletions: 1,
      totalFiles: 1,
      filesTruncated: false,
      files: [
        {
          path: "src/RefundController.java",
          previousPath: null,
          status: "modified",
          additions: 3,
          deletions: 1,
          blobSha: BLOB_SHA,
          patch: "@@ -1,2 +1,2 @@\n-oldRefund()\n+newRefund()",
          patchTruncated: false,
        },
      ],
    });

    const user = await signInReviewer();

    expect(await screen.findByText("src/RefundController.java · createRefund")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Inspect Diff" }));

    expect(commitSpy).toHaveBeenCalledWith("repo-1", COMMIT_SHA, true, expect.any(AbortSignal));
    expect(await screen.findByText(/\+newRefund\(\)/)).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Compare vs Baseline" }));
    expect(await screen.findByText("+1 lines · -1 lines")).toBeInTheDocument();
    expect(await screen.findByText(/\+ Require X-Request-Key\./)).toBeInTheDocument();
  }, 15_000);

  it("supports ?versionId= deep link and API-114 revalidation in Staff Review", async () => {
    let state: "NEEDS_REVALIDATION" | "IN_REVIEW" = "NEEDS_REVALIDATION";
    let reviewStage: "STAFF_REVIEW" | null = null;
    let revision = 2;

    vi.spyOn(reviewApi, "listReviewQueue").mockResolvedValue({
      items: [],
      page: 0,
      size: 20,
      totalElements: 0,
    });
    vi.spyOn(reviewApi, "getReviewContext").mockImplementation(async () => ({
      etag: `"${VER_ID}:${revision}:ctx"`,
      data: {
        version: {
          documentId: DOC_ID,
          versionId: VER_ID,
          state,
          reviewStage,
          revision,
          sourceBinding: null,
        },
        documentTitle: "Stale Review Guide",
        versionNo: 2,
        content: "# Stale Review Guide",
        contentFormat: "MARKDOWN",
        contentRef: null,
        contentRevisionNo: 1,
        submittedBy: STAFF_ID,
        submittedAt: "2026-12-12T09:00:00Z",
        reviewRound: 1,
        template: null,
        baseline: null,
        evidence: [
          {
            ref: EV_ID,
            kind: "MANUAL_DRAFT_CODE_COMMIT",
            sourceRef: "refs/heads/main",
            artifactRef: null,
            attachedAt: "2026-12-12T09:00:00Z",
          },
        ],
      },
    }));
    const revalidateSpy = vi
      .spyOn(authoringApi, "revalidateDocumentVersion")
      .mockImplementation(async () => {
        state = "IN_REVIEW";
        reviewStage = "STAFF_REVIEW";
        revision = 3;
        return {
          code: "DOCUMENT_REVALIDATED",
          message: "Restored",
          etag: `"${VER_ID}:3:ctx"`,
          data: {
            revalidationId: "rev-staff-1",
            documentVersionId: VER_ID,
            priorStage: "STAFF_REVIEW",
            resultingState: "IN_REVIEW",
            resultingReviewStage: "STAFF_REVIEW",
            outcome: "NO_RELEVANT_IMPACT",
            evidenceStatus: "VERIFIED",
            evaluatedHeadSha: "f".repeat(40),
            revision: 3,
            checkedAt: "2026-12-12T10:00:00Z",
          },
        };
      });

    const user = await signInReviewer(
      undefined,
      undefined,
      [],
      [`/workspaces/${WS_ID}/review?versionId=${VER_ID}`],
    );

    expect(await screen.findByText("Stale Review Guide")).toBeInTheDocument();
    expect(await screen.findByText("Source changed — revalidation required")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Revalidate Source" }));
    expect(revalidateSpy).toHaveBeenCalledWith(VER_ID, `"${VER_ID}:2:ctx"`);
    expect(
      await screen.findByText(/Source revalidated at ffffffff\. Version restored to Staff Review\./i),
    ).toBeInTheDocument();
    expect(
      await screen.findByRole("button", { name: "Pass to Manager Approval" }),
    ).toBeInTheDocument();
  }, 15_000);
});
