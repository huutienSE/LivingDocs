import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import type { AccessContext } from "@/api/authApi";
import * as authoringApi from "@/api/authoringApi";
import { ApiProblemError } from "@/api/client/problem";
import { AppProviders } from "@/app/App";
import { AppRoutes } from "@/app/router";
import { clearSession } from "@/auth/session";

const DEV_ID = "11111111-1111-4111-8111-111111111111";
const TENANT_ID = "22222222-2222-4222-8222-222222222222";
const WS_ID = "33333333-3333-4333-8333-333333333333";
const COL_ID = "44444444-4444-4444-8444-444444444444";
const REPO_ID = "55555555-5555-4555-8555-555555555555";
const DOC_ID = "66666666-6666-4666-8666-666666666666";
const VER_ID = "77777777-7777-4777-8777-777777777777";

async function signInAuthor() {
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
        permissions: ["WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_AUTHOR"],
        repositoryIds: [REPO_ID],
        repositoryGrantStatuses: [],
      },
    ],
  };

  vi.spyOn(authApi, "loginWithPassword").mockResolvedValue({
    accessToken: "jwt-dev",
    tokenType: "Bearer",
    expiresIn: 900,
  });
  vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(ctx);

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
    clearSession();
    vi.restoreAllMocks();
  });

  it("completes Create Document -> Create Draft -> Edit Content -> 412 recovery -> Submit", async () => {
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
      .mockRejectedValueOnce(new ApiProblemError({ status: 412, code: "REVISION_CONFLICT" }))
      .mockImplementationOnce(async (_verId, newContent) => {
        versionRev = 2;
        storedContent = newContent;
        return {
          etag: `"${VER_ID}:2"`,
          data: {
            documentId: DOC_ID,
            versionId: VER_ID,
            state: "DRAFT",
            reviewStage: null,
            revision: 2,
            sourceBinding: null,
          },
        };
      });

    const submitSpy = vi.spyOn(authoringApi, "submitForReview").mockImplementation(async () => {
      versionState = "IN_REVIEW";
      versionRev = 3;
      return {
        etag: `"${VER_ID}:3"`,
        data: {
          documentId: DOC_ID,
          versionId: VER_ID,
          state: "IN_REVIEW",
          reviewStage: "STAFF_REVIEW",
          revision: 3,
          sourceBinding: null,
        },
      };
    });

    const user = await signInAuthor();

    // 1. Create document
    const newDocButtons = await screen.findAllByRole("button", { name: /New Document/i });
    await user.click(newDocButtons[0]);
    await user.type(screen.getByLabelText("Document Title"), "Billing Service Runbook");
    await user.type(screen.getByLabelText("Collection ID"), COL_ID);
    await user.type(screen.getByLabelText("Repository Connection ID"), REPO_ID);
    await user.click(screen.getByRole("button", { name: "Create Document" }));

    expect(await screen.findByRole("heading", { name: "Billing Service Runbook" })).toBeInTheDocument();

    // 2. Create draft
    const newDraftButtons = await screen.findAllByRole("button", { name: "New Draft" });
    await user.click(newDraftButtons[0]);
    await user.click(screen.getByRole("button", { name: "Create Draft" }));

    const editor = await screen.findByLabelText("Markdown Content");
    expect(editor).toBeInTheDocument();

    // 3. Edit content -> first save hits 412 conflict, second succeeds
    await user.clear(editor);
    await user.type(editor, "# Billing Updated");
    await user.click(screen.getByRole("button", { name: "Save Draft" }));
    expect(await screen.findByText(/changed while you were editing/i)).toBeInTheDocument();

    await user.clear(editor);
    await user.type(editor, "# Billing Updated");
    await user.click(screen.getByRole("button", { name: "Save Draft" }));
    expect(await screen.findByText("Draft content saved.")).toBeInTheDocument();
    expect(patchSpy).toHaveBeenCalledTimes(2);

    // 4. Submit for Staff Review with rotated ETag
    await user.click(screen.getByRole("button", { name: "Submit for Review" }));
    await user.type(screen.getByLabelText("Note for Reviewer (optional)"), "Ready for checks");
    await user.click(screen.getByRole("button", { name: "Confirm Submit" }));

    expect(await screen.findByText("Draft submitted for Staff Review.")).toBeInTheDocument();
    expect(submitSpy).toHaveBeenCalledWith(
      VER_ID,
      `"${VER_ID}:2"`,
      "Ready for checks",
      expect.any(String),
    );
    expect(screen.getByLabelText("Markdown Content")).toHaveAttribute("readonly");
  });
});
