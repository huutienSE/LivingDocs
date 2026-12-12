import { act, cleanup, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, useNavigate, type NavigateFunction } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as approvalApi from "@/api/approvalApi";
import * as authApi from "@/api/authApi";
import type { AccessContext } from "@/api/authApi";
import * as authoringApi from "@/api/authoringApi";
import { ApiProblemError } from "@/api/client/problem";
import { AppProviders } from "@/app/App";
import { AppRoutes } from "@/app/router";
import { clearSession } from "@/auth/session";

const MANAGER_ID = "88888888-8888-4888-8888-888888888888";
const STAFF_ID = "11111111-1111-4111-8111-111111111111";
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

async function signInAndOpenApprovals(
  permissions = [
    "WORKSPACE_VIEW",
    "DOCUMENT_READ",
    "DOCUMENT_FINAL_APPROVE",
    "DOCUMENT_PUBLISH",
  ],
  roles = ["MANAGER"],
  extraGrants: AccessContext["workspaceGrants"] = [],
  initialEntries?: string[],
) {
  const ctx: AccessContext = {
    identityId: MANAGER_ID,
    tenantId: TENANT_ID,
    authzRevision: 1,
    evaluatedAt: "2026-12-09T03:00:00Z",
    tenantRoles: [],
    tenantPermissions: [],
    workspaceGrants: [
      {
        workspaceId: WS_ID,
        roles,
        permissions,
        repositoryIds: permissions.some(
          (p) => p === "DOCUMENT_FINAL_APPROVE" || p === "DOCUMENT_PUBLISH",
        )
          ? ["repo-1"]
          : [],
        repositoryGrantStatuses: [],
      },
      ...extraGrants,
    ],
  };

  vi.spyOn(authApi, "loginWithPassword").mockResolvedValue({
    accessToken: "jwt-manager",
    tokenType: "Bearer",
    expiresIn: 900,
  });
  const accessSpy = vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(ctx);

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
  await user.type(screen.getByLabelText("Email"), "manager@livingdocs.io");
  await user.type(screen.getByLabelText("Password"), "ValidPassword-1234");
  await user.click(screen.getByRole("button", { name: "Sign in" }));

  await screen.findByText("Workspace Overview");
  if (initialEntries?.[0]) {
    const deepLink = initialEntries[0];
    await act(async () => {
      captureNavigate?.(deepLink);
    });
  } else {
    await user.click(screen.getByRole("link", { name: "Approvals" }));
  }
  return { user, accessSpy };
}

describe("WorkspaceApprovalsPage", () => {
  afterEach(() => {
    cleanup();
    clearSession();
    vi.restoreAllMocks();
  });

  it("links Managers without verified repository grants to Repositories without calling listApprovalQueue", async () => {
    const queueSpy = vi.spyOn(approvalApi, "listApprovalQueue");

    await signInAndOpenApprovals(["WORKSPACE_VIEW"], ["MANAGER"]);

    expect(screen.getByText("Repository access required")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "View repository access" })).toHaveAttribute(
      "href",
      `/workspaces/${WS_ID}/repositories`,
    );
    expect(queueSpy).not.toHaveBeenCalled();
  });

  it("requires MANAGER role to open the approval queue", async () => {
    const queueSpy = vi.spyOn(approvalApi, "listApprovalQueue");

    await signInAndOpenApprovals(["WORKSPACE_VIEW", "DOCUMENT_READ"], ["DEVELOPER"]);

    expect(screen.getByText("Manager access required")).toBeInTheDocument();
    expect(queueSpy).not.toHaveBeenCalled();
  });

  it("allows showing all approval workspaces when only another workspace has DOCUMENT_FINAL_APPROVE", async () => {
    const queueSpy = vi.spyOn(approvalApi, "listApprovalQueue").mockResolvedValue({
      items: [],
      page: 0,
      size: 20,
      totalElements: 0,
      totalPages: 0,
    });

    const { user } = await signInAndOpenApprovals(["WORKSPACE_VIEW"], ["MANAGER"], [
      {
        workspaceId: OTHER_WS_ID,
        roles: ["MANAGER"],
        permissions: ["WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_FINAL_APPROVE"],
        repositoryIds: ["repo-2"],
        repositoryGrantStatuses: [],
      },
    ]);

    expect(queueSpy).not.toHaveBeenCalled();
    await user.click(screen.getByRole("button", { name: "Show all approval workspaces" }));
    expect(
      await screen.findByText("No versions awaiting manager approval"),
    ).toBeInTheDocument();
    expect(queueSpy).toHaveBeenCalledExactlyOnceWith(0, 20);
  });

  it("filters queue to active workspace, validates return/reject reasons, records FINAL_APPROVE, and loads History", async () => {
    let revision = 5;
    let state: "IN_REVIEW" | "APPROVED" | "PUBLISHED" = "IN_REVIEW";
    let reviewStage: "MANAGER_APPROVAL" | null = "MANAGER_APPROVAL";

    vi.spyOn(approvalApi, "listApprovalQueue").mockResolvedValue({
      items: [
        {
          documentId: DOC_ID,
          versionId: VER_ID,
          documentTitle: "Gateway Auth Guide",
          versionNo: 2,
          workspaceId: WS_ID,
          repositoryConnectionId: "repo-1",
          sourceSha: "c".repeat(40),
          revision: 5,
          state: "IN_REVIEW",
          reviewStage: "MANAGER_APPROVAL",
          staffPassedAt: "2026-12-09T03:05:00Z",
        },
        {
          documentId: "55555555-5555-4555-8555-555555555555",
          versionId: "44444444-4444-4444-8444-444444444444",
          documentTitle: "Other Workspace Guide",
          versionNo: 1,
          workspaceId: OTHER_WS_ID,
          repositoryConnectionId: "repo-2",
          sourceSha: "d".repeat(40),
          revision: 3,
          state: "IN_REVIEW",
          reviewStage: "MANAGER_APPROVAL",
          staffPassedAt: "2026-12-09T03:01:00Z",
        },
      ],
      page: 0,
      size: 20,
      totalElements: 2,
      totalPages: 1,
    });

    vi.spyOn(approvalApi, "getApprovalContext").mockImplementation(async () => ({
      etag: `"${VER_ID}:revision-${revision}"`,
      data: {
        version: {
          documentId: DOC_ID,
          versionId: VER_ID,
          state,
          reviewStage,
          revision,
          sourceBinding: {
            repositoryConnectionId: "repo-1",
            targetKind: "TRACKED_BRANCH",
            targetRef: "refs/heads/main",
            headSha: "c".repeat(40),
            comparisonSha: null,
            configRevision: null,
            capturedAt: "2026-12-09T03:00:00Z",
          },
        },
        documentTitle: "Gateway Auth Guide",
        versionNo: 2,
        workspaceId: WS_ID,
        awaitingManagerDecision: state === "IN_REVIEW",
        currentContent: {
          revisionNo: 2,
          contentRef: "s3://docs/v2.md",
          editorIdentityId: STAFF_ID,
          createdAt: "2026-12-09T03:02:00Z",
        },
        staffDecisions: [
          {
            decisionId: "sd-1",
            roundNo: 1,
            decision: "PASS",
            reviewerIdentityId: STAFF_ID,
            reason: "Verified against latest commit.",
            decidedAt: "2026-12-09T03:05:00Z",
          },
        ],
        approvalDecisions: [],
        evidence: [
          {
            evidenceId: EV_ID,
            evidenceType: "MANUAL_DRAFT_CODE_COMMIT",
            sourceRef: "refs/heads/main",
            artifactRef: null,
            attachedAt: "2026-12-09T03:00:00Z",
          },
        ],
      },
    }));

    vi.spyOn(authoringApi, "getDocumentVersion").mockResolvedValue({
      etag: `"${VER_ID}:revision-${revision}"`,
      data: {
        versionId: VER_ID,
        documentId: DOC_ID,
        versionNo: 2,
        state: "IN_REVIEW",
        reviewStage: "MANAGER_APPROVAL",
        revision: 5,
        creatorActorRef: "dev-1",
        initiatedByIdentityId: STAFF_ID,
        createdAt: "2026-12-09T03:00:00Z",
        templateVersionId: null,
        sourceSha: "c".repeat(40),
        sourceTargetKind: "TRACKED_BRANCH",
        sourceTargetRef: "refs/heads/main",
        sourceComparisonSha: null,
        sourceConfigRevision: null,
        sourceCapturedAt: null,
        content: "# Gateway Auth Guide\n\nVerified content preview.",
        contentFormat: "MARKDOWN",
        contentRef: null,
        contentRevisionNo: 2,
        editorIdentityId: STAFF_ID,
        contentCreatedAt: "2026-12-09T03:02:00Z",
      },
    });

    vi.spyOn(approvalApi, "listApprovalHistory").mockResolvedValue({
      documentId: DOC_ID,
      versionId: VER_ID,
      currentState: "APPROVED",
      currentReviewStage: null,
      currentRevision: 6,
      items: [
        {
          approvalDecisionId: "ad-1",
          roundNo: 1,
          approverIdentityId: MANAGER_ID,
          decision: "FINAL_APPROVE",
          reason: "Looks great",
          decidedAt: "2026-12-09T03:10:00Z",
          resultingState: "APPROVED",
          resultingStage: null,
          resultingRevision: 6,
          evidenceRefs: [EV_ID],
        },
      ],
      page: 0,
      size: 50,
      totalElements: 1,
      totalPages: 1,
    });

    const decideSpy = vi
      .spyOn(approvalApi, "recordManagerDecision")
      .mockImplementation(async () => {
        revision = 6;
        state = "APPROVED";
        reviewStage = null;
        return {
          etag: `"${VER_ID}:revision-6"`,
          data: {
            documentId: DOC_ID,
            versionId: VER_ID,
            state: "APPROVED",
            reviewStage: null,
            revision: 6,
            sourceBinding: null,
          },
        };
      });

    const publishSpy = vi
      .spyOn(approvalApi, "publishDocumentVersion")
      .mockImplementation(async () => {
        revision = 7;
        state = "PUBLISHED";
        reviewStage = null;
        return {
          etag: `"${VER_ID}:revision-7"`,
          data: {
            documentId: DOC_ID,
            versionId: VER_ID,
            state: "PUBLISHED",
            reviewStage: null,
            revision: 7,
            sourceBinding: null,
            publishedAt: "2026-12-12T12:00:00Z",
          },
        };
      });

    const { user } = await signInAndOpenApprovals();

    expect(await screen.findByText("Approval Queue (1)")).toBeInTheDocument();
    expect(screen.queryByText("Other Workspace Guide")).not.toBeInTheDocument();
    expect(await screen.findByText(/Verified content preview\./)).toBeInTheDocument();

    for (const label of ["Return to Staff", "Return to Developer", "Reject Version"]) {
      await user.click(screen.getByLabelText(label));
      await user.click(
        screen.getByRole("button", {
          name: label === "Reject Version" ? "Reject" : label,
        }),
      );
      expect(
        await screen.findByText("Provide a reason before returning or rejecting this version."),
      ).toBeInTheDocument();
    }
    expect(decideSpy).not.toHaveBeenCalled();

    await user.click(screen.getByLabelText("Final Approve"));
    await user.type(screen.getByLabelText("Approval Note (optional)"), "Looks great");
    await user.click(screen.getByRole("button", { name: "Final Approve" }));

    expect(await screen.findByText("Version approved.")).toBeInTheDocument();
    expect(decideSpy).toHaveBeenCalledWith(
      VER_ID,
      {
        decision: "FINAL_APPROVE",
        reason: "Looks great",
        evidenceRefs: [EV_ID],
      },
      `"${VER_ID}:revision-5"`,
      expect.any(String),
    );

    expect(await screen.findByText("Ready to Publish")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Publish Version" }));
    expect(publishSpy).toHaveBeenCalledWith(
      VER_ID,
      `"${VER_ID}:revision-6"`,
      expect.any(String),
    );
    expect(await screen.findByText("Version published.")).toBeInTheDocument();
    expect(await screen.findByText(/This version is published/)).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "History" }));
    expect(await screen.findByText(/1 evidence item\(s\) attached/)).toBeInTheDocument();
  }, 15_000);

  it("displays self-approval error on 403 SELF_APPROVAL_FORBIDDEN without re-fetching AccessContext", async () => {
    vi.spyOn(approvalApi, "listApprovalQueue").mockResolvedValue({
      items: [
        {
          documentId: DOC_ID,
          versionId: VER_ID,
          documentTitle: "Self Submitted Guide",
          versionNo: 1,
          workspaceId: WS_ID,
          repositoryConnectionId: "repo-1",
          sourceSha: "c".repeat(40),
          revision: 4,
          state: "IN_REVIEW",
          reviewStage: "MANAGER_APPROVAL",
          staffPassedAt: "2026-12-09T03:05:00Z",
        },
      ],
      page: 0,
      size: 20,
      totalElements: 1,
      totalPages: 1,
    });
    vi.spyOn(approvalApi, "getApprovalContext").mockResolvedValue({
      etag: `"${VER_ID}:revision-4"`,
      data: {
        version: {
          documentId: DOC_ID,
          versionId: VER_ID,
          state: "IN_REVIEW",
          reviewStage: "MANAGER_APPROVAL",
          revision: 4,
          sourceBinding: null,
        },
        documentTitle: "Self Submitted Guide",
        versionNo: 1,
        workspaceId: WS_ID,
        awaitingManagerDecision: true,
        currentContent: null,
        staffDecisions: [],
        approvalDecisions: [],
        evidence: [],
      },
    });
    vi.spyOn(authoringApi, "getDocumentVersion").mockRejectedValue(
      new ApiProblemError({ status: 404, code: "DOCUMENT_VERSION_NOT_FOUND" }),
    );
    vi.spyOn(approvalApi, "recordManagerDecision").mockRejectedValue(
      new ApiProblemError({ status: 403, code: "SELF_APPROVAL_FORBIDDEN" }),
    );

    const { user, accessSpy } = await signInAndOpenApprovals();
    const callsBeforeSubmit = accessSpy.mock.calls.length;

    await screen.findByText(/Content preview is unavailable/);
    await user.click(await screen.findByRole("button", { name: "Final Approve" }));

    expect(
      await screen.findByText("You cannot approve your own submission. Ask another manager."),
    ).toBeInTheDocument();
    expect(accessSpy).toHaveBeenCalledTimes(callsBeforeSubmit);
    expect(screen.getByRole("heading", { name: "Approvals" })).toBeInTheDocument();
  });

  it("refetches approval context on 412 REVISION_CONFLICT", async () => {
    vi.spyOn(approvalApi, "listApprovalQueue").mockResolvedValue({
      items: [
        {
          documentId: DOC_ID,
          versionId: VER_ID,
          documentTitle: "Concurrent Guide",
          versionNo: 1,
          workspaceId: WS_ID,
          repositoryConnectionId: "repo-1",
          sourceSha: null,
          revision: 4,
          state: "IN_REVIEW",
          reviewStage: "MANAGER_APPROVAL",
          staffPassedAt: null,
        },
      ],
      page: 0,
      size: 20,
      totalElements: 1,
      totalPages: 1,
    });
    const ctxSpy = vi
      .spyOn(approvalApi, "getApprovalContext")
      .mockResolvedValueOnce({
        etag: `"${VER_ID}:revision-4"`,
        data: {
          version: {
            documentId: DOC_ID,
            versionId: VER_ID,
            state: "IN_REVIEW",
            reviewStage: "MANAGER_APPROVAL",
            revision: 4,
            sourceBinding: null,
          },
          documentTitle: "Concurrent Guide",
          versionNo: 1,
          workspaceId: WS_ID,
          awaitingManagerDecision: true,
          currentContent: null,
          staffDecisions: [],
          approvalDecisions: [],
          evidence: [],
        },
      })
      .mockResolvedValueOnce({
        etag: `"${VER_ID}:revision-5"`,
        data: {
          version: {
            documentId: DOC_ID,
            versionId: VER_ID,
            state: "IN_REVIEW",
            reviewStage: "MANAGER_APPROVAL",
            revision: 5,
            sourceBinding: null,
          },
          documentTitle: "Concurrent Guide",
          versionNo: 1,
          workspaceId: WS_ID,
          awaitingManagerDecision: true,
          currentContent: null,
          staffDecisions: [],
          approvalDecisions: [],
          evidence: [],
        },
      });
    vi.spyOn(authoringApi, "getDocumentVersion").mockResolvedValue({
      etag: `"${VER_ID}:revision-4"`,
      data: {
        versionId: VER_ID,
        documentId: DOC_ID,
        versionNo: 1,
        state: "IN_REVIEW",
        reviewStage: "MANAGER_APPROVAL",
        revision: 4,
        creatorActorRef: "dev-1",
        initiatedByIdentityId: STAFF_ID,
        createdAt: "2026-12-09T03:00:00Z",
        templateVersionId: null,
        sourceSha: null,
        sourceTargetKind: null,
        sourceTargetRef: null,
        sourceComparisonSha: null,
        sourceConfigRevision: null,
        sourceCapturedAt: null,
        content: "# Concurrent Guide",
        contentFormat: "MARKDOWN",
        contentRef: null,
        contentRevisionNo: 1,
        editorIdentityId: STAFF_ID,
        contentCreatedAt: "2026-12-09T03:00:00Z",
      },
    });
    vi.spyOn(approvalApi, "recordManagerDecision").mockRejectedValue(
      new ApiProblemError({ status: 412, code: "REVISION_CONFLICT" }),
    );

    const { user } = await signInAndOpenApprovals();
    await screen.findByText("# Concurrent Guide");

    await user.click(screen.getByRole("button", { name: "Final Approve" }));

    expect(
      await screen.findByText("This item changed while you were editing. Refresh and try again."),
    ).toBeInTheDocument();
    expect(ctxSpy).toHaveBeenCalledTimes(2);
  });

  it("handles 409 SOURCE_CHANGED_REVALIDATION_REQUIRED on Publish -> API-114 Revalidate -> retry Publish -> PUBLISHED", async () => {
    let state: authoringApi.DocumentState = "APPROVED";
    let revision = 6;

    vi.spyOn(approvalApi, "listApprovalQueue").mockResolvedValue({
      items: [],
      page: 0,
      size: 20,
      totalElements: 0,
      totalPages: 0,
    });
    vi.spyOn(approvalApi, "getApprovalContext").mockImplementation(async () => ({
      etag: `"${VER_ID}:revision-${revision}"`,
      data: {
        version: {
          documentId: DOC_ID,
          versionId: VER_ID,
          state,
          reviewStage: null,
          revision,
          sourceBinding: {
            repositoryConnectionId: "repo-1",
            targetKind: "TRACKED_BRANCH",
            targetRef: "refs/heads/main",
            headSha: "c".repeat(40),
            comparisonSha: null,
            configRevision: "v1",
            capturedAt: "2026-12-09T03:00:00Z",
          },
        },
        documentTitle: "Publish Revalidation Guide",
        versionNo: 2,
        workspaceId: WS_ID,
        awaitingManagerDecision: false,
        currentContent: {
          revisionNo: 2,
          contentRef: "s3://docs/v2.md",
          editorIdentityId: STAFF_ID,
          createdAt: "2026-12-09T03:02:00Z",
        },
        staffDecisions: [],
        approvalDecisions: [],
        evidence: [],
      },
    }));
    vi.spyOn(authoringApi, "getDocumentVersion").mockResolvedValue({
      etag: `"${VER_ID}:revision-6"`,
      data: {
        versionId: VER_ID,
        documentId: DOC_ID,
        versionNo: 2,
        state: "APPROVED",
        reviewStage: null,
        revision: 6,
        creatorActorRef: "dev-1",
        initiatedByIdentityId: STAFF_ID,
        createdAt: "2026-12-09T03:00:00Z",
        templateVersionId: null,
        sourceSha: "c".repeat(40),
        sourceTargetKind: "TRACKED_BRANCH",
        sourceTargetRef: "refs/heads/main",
        sourceComparisonSha: null,
        sourceConfigRevision: "v1",
        sourceCapturedAt: null,
        content: "# Publish Revalidation Guide",
        contentFormat: "MARKDOWN",
        contentRef: null,
        contentRevisionNo: 2,
        editorIdentityId: STAFF_ID,
        contentCreatedAt: "2026-12-09T03:02:00Z",
      },
    });

    const publishSpy = vi
      .spyOn(approvalApi, "publishDocumentVersion")
      .mockImplementationOnce(async () => {
        state = "NEEDS_REVALIDATION";
        revision = 7;
        throw new ApiProblemError({
          status: 409,
          code: "SOURCE_CHANGED_REVALIDATION_REQUIRED",
          correlationId: "corr-pub-409",
        });
      })
      .mockImplementationOnce(async () => {
        state = "PUBLISHED";
        revision = 9;
        return {
          etag: `"${VER_ID}:revision-9"`,
          data: {
            documentId: DOC_ID,
            versionId: VER_ID,
            state: "PUBLISHED",
            reviewStage: null,
            revision: 9,
            sourceBinding: null,
            publishedAt: "2026-12-12T12:15:00Z",
          },
        };
      });

    const revalidateSpy = vi
      .spyOn(authoringApi, "revalidateDocumentVersion")
      .mockImplementation(async () => {
        state = "APPROVED";
        revision = 8;
        return {
          code: "DOCUMENT_REVALIDATED",
          message: "Approved checkpoint restored",
          etag: `"${VER_ID}:revision-8"`,
          data: {
            revalidationId: "rev-app-1",
            documentVersionId: VER_ID,
            priorStage: "APPROVED",
            resultingState: "APPROVED",
            resultingReviewStage: null,
            outcome: "NO_RELEVANT_IMPACT",
            evidenceStatus: "VERIFIED",
            evaluatedHeadSha: "e".repeat(40),
            revision: 8,
            checkedAt: "2026-12-12T12:10:00Z",
          },
        };
      });

    const { user } = await signInAndOpenApprovals(
      undefined,
      undefined,
      [],
      [`/workspaces/${WS_ID}/approvals?versionId=${VER_ID}`],
    );

    expect(await screen.findByText("Ready to Publish")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Publish Version" }));

    expect(
      await screen.findByText(
        /The repository changed since last review\. Revalidate before continuing\./i,
      ),
    ).toBeInTheDocument();
    expect(await screen.findByText("Source changed — revalidation required")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Revalidate Source" }));
    expect(revalidateSpy).toHaveBeenCalledWith(VER_ID, `"${VER_ID}:revision-7"`);
    expect(await screen.findByText("Ready to Publish")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Publish Version" }));
    expect(publishSpy).toHaveBeenCalledTimes(2);
    expect(await screen.findByText("Version published.")).toBeInTheDocument();
  }, 15_000);

  it("surfaces 403 PUBLISH_FORBIDDEN and 503 PUBLISH_BUSY cleanly when publishing fails", async () => {
    vi.spyOn(approvalApi, "listApprovalQueue").mockResolvedValue({
      items: [],
      page: 0,
      size: 20,
      totalElements: 0,
      totalPages: 0,
    });
    vi.spyOn(approvalApi, "getApprovalContext").mockResolvedValue({
      etag: `"${VER_ID}:revision-6"`,
      data: {
        version: {
          documentId: DOC_ID,
          versionId: VER_ID,
          state: "APPROVED",
          reviewStage: null,
          revision: 6,
          sourceBinding: null,
        },
        documentTitle: "Publish Error Guide",
        versionNo: 1,
        workspaceId: WS_ID,
        awaitingManagerDecision: false,
        currentContent: null,
        staffDecisions: [],
        approvalDecisions: [],
        evidence: [],
      },
    });
    vi.spyOn(authoringApi, "getDocumentVersion").mockRejectedValue(
      new ApiProblemError({ status: 404, code: "DOCUMENT_VERSION_NOT_FOUND" }),
    );
    vi.spyOn(approvalApi, "publishDocumentVersion")
      .mockRejectedValueOnce(new ApiProblemError({ status: 503, code: "PUBLISH_BUSY" }))
      .mockRejectedValueOnce(new ApiProblemError({ status: 403, code: "PUBLISH_FORBIDDEN" }));

    const { user } = await signInAndOpenApprovals(
      undefined,
      undefined,
      [],
      [`/workspaces/${WS_ID}/approvals?versionId=${VER_ID}`],
    );

    await user.click(await screen.findByRole("button", { name: "Publish Version" }));
    expect(
      await screen.findByText("Publishing is temporarily busy. Retry shortly."),
    ).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Publish Version" }));
    expect(
      await screen.findByText("You do not have permission to publish this document version."),
    ).toBeInTheDocument();
  }, 15_000);
});
