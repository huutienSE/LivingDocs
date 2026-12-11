import { cleanup, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import type { AccessContext } from "@/api/authApi";
import * as authoringApi from "@/api/authoringApi";
import { ApiProblemError } from "@/api/client/problem";
import * as githubIntegrationApi from "@/api/githubIntegrationApi";
import { AppProviders } from "@/app/App";
import { AppRoutes } from "@/app/router";
import { clearSession } from "@/auth/session";

const DEV_ID = "11111111-1111-4111-8111-111111111111";
const TENANT_ID = "22222222-2222-4222-8222-222222222222";
const WS_ID = "33333333-3333-4333-8333-333333333333";
const OTHER_WS_ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const COL_ID = "44444444-4444-4444-8444-444444444444";
const REPO_ID = "55555555-5555-4555-8555-555555555555";
const DOC_ID = "66666666-6666-4666-8666-666666666666";
const OTHER_DOC_ID = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const VER_ID = "77777777-7777-4777-8777-777777777777";

async function signInAuthor(options?: {
  permissions?: string[];
  extraWorkspaceGrants?: AccessContext["workspaceGrants"];
}) {
  const ctx: AccessContext = {
    identityId: DEV_ID,
    tenantId: TENANT_ID,
    authzRevision: 1,
    evaluatedAt: "2026-12-05T03:00:00Z",
    tenantRoles: [],
    tenantPermissions: [],
    workspaceGrants: [
      {
        workspaceId: WS_ID,
        roles: ["DEVELOPER"],
        permissions: options?.permissions ?? ["WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_AUTHOR"],
        repositoryIds: [REPO_ID],
        repositoryGrantStatuses: [],
      },
      ...(options?.extraWorkspaceGrants ?? []),
    ],
  };

  vi.spyOn(authApi, "loginWithPassword").mockResolvedValue({
    accessToken: "jwt-dev",
    tokenType: "Bearer",
    expiresIn: 900,
  });
  vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(ctx);
  vi.spyOn(githubIntegrationApi, "listAllWorkspaceRepositoryConnections").mockResolvedValue([
    {
      repositoryConnectionId: REPO_ID,
      repositoryFullName: "acme/billing-service",
      defaultBranch: "main",
      status: "ACTIVE",
    },
  ]);

  render(
    <AppProviders>
      <MemoryRouter initialEntries={["/login"]}>
        <AppRoutes />
      </MemoryRouter>
    </AppProviders>,
  );

  const user = userEvent.setup();
  await user.type(screen.getByLabelText("Email"), "dev@livingdocs.io");
  await user.type(screen.getByLabelText("Password"), "ValidPassword-1234");
  await user.click(screen.getByRole("button", { name: "Sign in" }));

  await screen.findByText("Workspace Overview");
  await user.click(screen.getByRole("link", { name: "Documents" }));
  return user;
}

describe("WorkspaceDocumentsPage", () => {
  afterEach(() => {
    cleanup();
    clearSession();
    vi.restoreAllMocks();
  });

  it("completes Create Document (verified repo select) -> Create Draft -> preserves edits on 412 -> Submit", async () => {
    let versionState: "DRAFT" | "IN_REVIEW" = "DRAFT";
    let versionRev = 1;
    let storedContent = "# Initial Runbook";

    vi.spyOn(authoringApi, "createDocument").mockResolvedValue({
      documentId: DOC_ID,
      workspaceId: WS_ID,
      collectionId: COL_ID,
      repositoryConnectionId: REPO_ID,
      title: "Billing Service Runbook",
      ownershipRef: DEV_ID,
      status: "ACTIVE",
    });

    vi.spyOn(authoringApi, "getDocument").mockImplementation(async () => ({
      documentId: DOC_ID,
      workspaceId: WS_ID,
      collectionId: COL_ID,
      repositoryConnectionId: REPO_ID,
      title: "Billing Service Runbook",
      ownershipRef: DEV_ID,
      status: "ACTIVE",
      createdAt: "2026-12-05T03:00:00Z",
      updatedAt: "2026-12-05T03:00:00Z",
      latestVersionId: versionRev >= 1 ? VER_ID : null,
    }));

    let hasDraft = false;
    vi.spyOn(authoringApi, "getDocumentVersions").mockImplementation(async () => ({
      documentId: DOC_ID,
      items: hasDraft
        ? [
            {
              versionId: VER_ID,
              versionNo: 1,
              state: versionState,
              reviewStage: versionState === "IN_REVIEW" ? "STAFF_REVIEW" : null,
              revision: versionRev,
              creatorActorRef: DEV_ID,
              createdAt: "2026-12-05T03:05:00Z",
            },
          ]
        : [],
      page: 0,
      size: 20,
      totalElements: hasDraft ? 1 : 0,
    }));

    vi.spyOn(authoringApi, "createDraft").mockImplementation(async (_docId, payload) => {
      hasDraft = true;
      storedContent = payload.content;
      return {
        versionId: VER_ID,
        documentId: DOC_ID,
        versionNo: 1,
        state: "DRAFT",
        revision: 1,
        sourceSha: "b".repeat(40),
        createdAt: "2026-12-05T03:05:00Z",
      };
    });

    vi.spyOn(authoringApi, "getDocumentVersion").mockImplementation(async () => ({
      etag: `"${VER_ID}:${versionRev}"`,
      data: {
        versionId: VER_ID,
        documentId: DOC_ID,
        versionNo: 1,
        state: versionState,
        reviewStage: versionState === "IN_REVIEW" ? "STAFF_REVIEW" : null,
        revision: versionRev,
        creatorActorRef: DEV_ID,
        initiatedByIdentityId: DEV_ID,
        createdAt: "2026-12-05T03:05:00Z",
        templateVersionId: null,
        sourceSha: "b".repeat(40),
        sourceTargetKind: "TRACKED_BRANCH",
        sourceTargetRef: "refs/heads/main",
        sourceComparisonSha: null,
        sourceConfigRevision: null,
        sourceCapturedAt: "2026-12-05T03:05:00Z",
        content: storedContent,
        contentFormat: "MARKDOWN",
        contentRef: null,
        contentRevisionNo: versionRev,
        editorIdentityId: DEV_ID,
        contentCreatedAt: "2026-12-05T03:05:00Z",
      },
    }));

    const patchSpy = vi
      .spyOn(authoringApi, "patchDraftContent")
      .mockImplementationOnce(async () => {
        // Simulate concurrent update on server before 412 conflict refetch
        versionRev = 2;
        storedContent = "# Concurrent Server Edit";
        throw new ApiProblemError({ status: 412, code: "REVISION_CONFLICT" });
      })
      .mockImplementationOnce(async (_verId, newContent) => {
        versionRev = 3;
        storedContent = newContent;
        return {
          etag: `"${VER_ID}:3"`,
          data: {
            documentId: DOC_ID,
            versionId: VER_ID,
            state: "DRAFT",
            reviewStage: null,
            revision: 3,
            sourceBinding: null,
          },
        };
      });

    const submitSpy = vi.spyOn(authoringApi, "submitForReview").mockImplementation(async () => {
      versionState = "IN_REVIEW";
      versionRev = 4;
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

    const user = await signInAuthor();

    // 1. Create document using verified repository quick-select
    const newDocButtons = await screen.findAllByRole("button", { name: /New Document/i });
    await user.click(newDocButtons[0]);
    expect(
      await screen.findByRole("option", { name: "acme/billing-service (55555555)" }),
    ).toBeInTheDocument();
    await user.type(screen.getByLabelText("Document Title"), "Billing Service Runbook");
    await user.type(screen.getByLabelText("Collection ID"), COL_ID);
    await user.selectOptions(screen.getByLabelText("Verified repositories"), REPO_ID);
    await user.click(screen.getByRole("button", { name: "Create Document" }));

    expect(await screen.findByRole("heading", { name: "Billing Service Runbook" })).toBeInTheDocument();
    expect(await screen.findByText("acme/billing-service")).toBeInTheDocument();

    // 2. Create draft
    const newDraftButtons = await screen.findAllByRole("button", { name: "New Draft" });
    await user.click(newDraftButtons[0]);
    await user.click(screen.getByRole("button", { name: "Create Draft" }));

    const editor = (await screen.findByLabelText("Markdown Content")) as HTMLTextAreaElement;
    expect(editor).toBeInTheDocument();

    // 3. Edit content -> first save hits 412 conflict, unsaved edits remain intact, second save uses new ETag
    await user.clear(editor);
    await user.type(editor, "# Billing Updated");
    await user.click(screen.getByRole("button", { name: "Save Draft" }));
    expect(await screen.findByText(/changed while you were editing/i)).toBeInTheDocument();
    expect(editor.value).toBe("# Billing Updated");
    expect(
      await screen.findByRole("button", { name: "Discard & reload server content" }),
    ).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Save Draft" }));
    expect(await screen.findByText("Draft content saved.")).toBeInTheDocument();
    expect(patchSpy).toHaveBeenCalledTimes(2);
    expect(patchSpy).toHaveBeenNthCalledWith(2, VER_ID, "# Billing Updated", `"${VER_ID}:2"`);

    // 4. Submit for Staff Review with rotated ETag
    await user.click(screen.getByRole("button", { name: "Submit for Review" }));
    await user.type(screen.getByLabelText("Note for Reviewer (optional)"), "Ready for checks");
    await user.click(screen.getByRole("button", { name: "Confirm Submit" }));

    expect(await screen.findByText("Draft submitted for Staff Review.")).toBeInTheDocument();
    expect(submitSpy).toHaveBeenCalledWith(
      VER_ID,
      `"${VER_ID}:3"`,
      "Ready for checks",
      expect.any(String),
    );
    expect(screen.getByLabelText("Markdown Content")).toHaveAttribute("readonly");
  }, 15_000);

  it("navigates across workspaces when opening a document by ID or blocks ungranted workspace", async () => {
    vi.spyOn(authoringApi, "getDocument").mockImplementation(async (docId) => {
      if (docId === OTHER_DOC_ID) {
        return {
          documentId: OTHER_DOC_ID,
          workspaceId: OTHER_WS_ID,
          collectionId: COL_ID,
          repositoryConnectionId: REPO_ID,
          title: "Cross Workspace Doc",
          ownershipRef: DEV_ID,
          status: "ACTIVE",
          createdAt: "2026-12-05T03:00:00Z",
          updatedAt: "2026-12-05T03:00:00Z",
          latestVersionId: null,
        };
      }
      return {
        documentId: DOC_ID,
        workspaceId: "cccccccc-cccc-4ccc-8ccc-cccccccccccc",
        collectionId: COL_ID,
        repositoryConnectionId: REPO_ID,
        title: "Ungranted Workspace Doc",
        ownershipRef: DEV_ID,
        status: "ACTIVE",
        createdAt: "2026-12-05T03:00:00Z",
        updatedAt: "2026-12-05T03:00:00Z",
        latestVersionId: null,
      };
    });

    vi.spyOn(authoringApi, "getDocumentVersions").mockResolvedValue({
      documentId: OTHER_DOC_ID,
      items: [],
      page: 0,
      size: 20,
      totalElements: 0,
    });

    const user = await signInAuthor({
      extraWorkspaceGrants: [
        {
          workspaceId: OTHER_WS_ID,
          roles: ["DEVELOPER"],
          permissions: ["WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_AUTHOR"],
          repositoryIds: [REPO_ID],
          repositoryGrantStatuses: [],
        },
      ],
    });

    const openInput = await screen.findByLabelText("Open document by ID");
    await user.type(openInput, OTHER_DOC_ID);
    await user.click(screen.getByRole("button", { name: "Open" }));

    expect(await screen.findByRole("heading", { name: "Cross Workspace Doc" })).toBeInTheDocument();
    expect((screen.getByLabelText("Workspace") as HTMLSelectElement).value).toBe(OTHER_WS_ID);

    const openInputAfterNav = screen.getByLabelText("Open document by ID");
    await user.type(openInputAfterNav, DOC_ID);
    await user.click(screen.getByRole("button", { name: "Open" }));

    expect(await screen.findByText("This document belongs to a different workspace.")).toBeInTheDocument();
  }, 15_000);

  it("enforces read-only mode when DOCUMENT_AUTHOR permission is absent", async () => {
    await signInAuthor({
      permissions: ["WORKSPACE_VIEW", "DOCUMENT_READ"],
    });

    expect(
      await screen.findByText(
        "You have read-only access in this workspace. Creating, editing, and submitting drafts require author permissions.",
      ),
    ).toBeInTheDocument();

    for (const button of screen.getAllByRole("button", { name: /New Document/i })) {
      expect(button).toBeDisabled();
    }
  });
});
