import { act, cleanup, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, useNavigate, type NavigateFunction } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import type { AccessContext } from "@/api/authApi";
import * as authoringApi from "@/api/authoringApi";
import { apiClient } from "@/api/client/axiosInstance";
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

function NavCapture({ onReady }: { onReady: (navigate: NavigateFunction) => void }) {
  const navigate = useNavigate();
  onReady(navigate);
  return null;
}

async function signInAuthor(options?: {
  permissions?: string[];
  roles?: string[];
  extraWorkspaceGrants?: AccessContext["workspaceGrants"];
  initialEntries?: string[];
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
        roles: options?.roles ?? ["DEVELOPER"],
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
  await user.type(screen.getByLabelText("Email"), "dev@livingdocs.io");
  await user.type(screen.getByLabelText("Password"), "ValidPassword-1234");
  await user.click(screen.getByRole("button", { name: "Sign in" }));

  await screen.findByText("Workspace Overview");
  if (options?.initialEntries?.[0]) {
    const deepLink = options.initialEntries[0];
    await act(async () => {
      captureNavigate?.(deepLink);
    });
  } else {
    await user.click(screen.getByRole("link", { name: "Documents" }));
  }
  return user;
}

describe("WorkspaceDocumentsPage", () => {
  afterEach(() => {
    cleanup();
    clearSession();
    vi.restoreAllMocks();
  });

  it("sends the S04 template contract, retains section input on rejection, and refreshes the list after creation", async () => {
    const originalAdapter = apiClient.defaults.adapter;
    const writes: unknown[] = [];
    const metadata = {
      templateId: DOC_ID, scopeType: "WORKSPACE", scopeRef: WS_ID, name: "Endpoint Reference",
      documentType: "API_REFERENCE", status: "ACTIVE", createdAt: "2026-12-20T00:00:00Z",
      updatedAt: "2026-12-20T00:00:00Z",
    };
    let created = false;
    apiClient.defaults.adapter = async (config) => {
      if (config.url !== `/api/v1/workspaces/${WS_ID}/templates`) {
        throw new ApiProblemError({ status: 404, code: "NOT_FOUND" });
      }
      if (config.method === "post") {
        const body = JSON.parse(config.data);
        writes.push(body);
        if (writes.length === 1) {
          throw new ApiProblemError({ status: 409, code: "TEMPLATE_NAME_CONFLICT", detail: "A template with this name already exists." });
        }
        created = true;
        return { config, headers: {}, status: 201, statusText: "Created", data: {
          code: "TEMPLATE_CREATED", message: "Created", data: {
            ...metadata, versionId: VER_ID, versionNo: 1, structureRef: "template://fixture/v1",
            sections: body.sections, placeholders: [], formattingRules: {},
          },
        } };
      }
      return { config, headers: {}, status: 200, statusText: "OK", data: {
        code: "TEMPLATES_LISTED", message: "OK", data: {
          items: created ? [{ ...metadata, latestVersionId: VER_ID, latestVersionNo: 1 }] : [],
          page: 0, size: 20, totalElements: Number(created), totalPages: Number(created),
        },
      } };
    };
    try {
      const user = await signInAuthor({ roles: ["TECHNICAL_LEAD"] });
      await user.click(screen.getByRole("button", { name: "Templates" }));
      const save = screen.getByRole("button", { name: "Save Template" });
      await user.type(screen.getByLabelText("Template Title"), "Endpoint Reference");
      expect(save).toBeDisabled();
      await user.type(screen.getByLabelText("Document Type"), "API_REFERENCE");
      await user.click(screen.getByRole("button", { name: "Add Section" }));
      await user.type(screen.getByLabelText("Section Title"), "Overview");
      await user.type(screen.getByLabelText("Section Description"), "Use the verified HTTP route.");
      await user.click(save);
      await screen.findByText(/already exists|TEMPLATE_NAME_CONFLICT/i);
      expect(screen.getByLabelText("Section Description")).toHaveValue("Use the verified HTTP route.");
      await user.click(save);
      expect(await screen.findByRole("cell", { name: "Endpoint Reference" })).toBeVisible();
      expect(screen.getByRole("cell", { name: "API_REFERENCE" })).toBeVisible();
      expect(writes).toEqual(Array(2).fill({
        name: "Endpoint Reference",
        documentType: "API_REFERENCE",
        sections: [{ key: "section-1", title: "Overview", description: "Use the verified HTTP route.", required: true, order: 0 }],
      }));
    } finally {
      apiClient.defaults.adapter = originalAdapter;
    }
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

    vi.spyOn(githubIntegrationApi, "listRepositoryCommits").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      ref: "refs/heads/main",
      page: 0,
      size: 15,
      hasMore: false,
      items: [
        {
          sha: "b".repeat(40),
          shortSha: "bbbbbbb",
          messageHeadline: "docs: billing runbook",
          authorName: "Dev",
          authorLogin: "dev",
          committedAt: "2026-12-05T03:00:00Z",
          parentShas: [],
        },
      ],
    });
    vi.spyOn(githubIntegrationApi, "getRepositoryCommit").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      sha: "b".repeat(40),
      shortSha: "bbbbbbb",
      messageHeadline: "docs: billing runbook",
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
    vi.spyOn(githubIntegrationApi, "listRepositoryPullRequests").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      state: "open",
      page: 0,
      size: 15,
      hasMore: false,
      items: [],
    });
    vi.spyOn(githubIntegrationApi, "getRepositoryPullRequest").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      number: 1,
      title: "PR #1",
      state: "open",
      headRef: "main",
      headSha: "b".repeat(40),
      baseRef: "main",
      baseSha: "a".repeat(40),
      authorLogin: "dev",
      updatedAt: "2026-12-05T03:00:00Z",
      draft: false,
      additions: 0,
      deletions: 0,
      changedFiles: 0,
      filesTruncated: false,
      files: [],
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

  it("supports 2-pane CreateDraft commit diff selection, Split Source Diff, Compare Versions, and verified Source Links", async () => {
    const VER_2_ID = "88888888-8888-4888-8888-888888888888";
    const COMMIT_SHA = "b".repeat(40);
    const BLOB_SHA = "e".repeat(40);

    vi.spyOn(authoringApi, "getDocument").mockResolvedValue({
      documentId: DOC_ID,
      workspaceId: WS_ID,
      collectionId: COL_ID,
      repositoryConnectionId: REPO_ID,
      title: "Payments API Guide",
      ownershipRef: DEV_ID,
      status: "ACTIVE",
      createdAt: "2026-12-05T03:00:00Z",
      updatedAt: "2026-12-12T10:00:00Z",
      latestVersionId: VER_2_ID,
    });

    let storedLinks: authoringApi.DocumentSourceLinkView[] = [
      {
        id: "link-1",
        documentId: DOC_ID,
        documentVersionId: VER_2_ID,
        sourcePath: "src/main/java/com/acme/payments/RefundController.java",
        symbol: "createRefund",
        sectionRef: null,
      },
    ];

    vi.spyOn(authoringApi, "getDocumentVersions").mockResolvedValue({
      documentId: DOC_ID,
      items: [
        {
          versionId: VER_2_ID,
          versionNo: 2,
          state: "DRAFT",
          reviewStage: null,
          revision: 1,
          creatorActorRef: DEV_ID,
          createdAt: "2026-12-12T10:00:00Z",
        },
        {
          versionId: VER_ID,
          versionNo: 1,
          state: "PUBLISHED",
          reviewStage: null,
          revision: 4,
          creatorActorRef: DEV_ID,
          createdAt: "2026-12-05T03:05:00Z",
        },
      ],
      page: 0,
      size: 20,
      totalElements: 2,
    });

    vi.spyOn(authoringApi, "getDocumentVersion").mockImplementation(async (versionId) => {
      if (versionId === VER_ID) {
        return {
          etag: `"${VER_ID}:4"`,
          data: {
            versionId: VER_ID,
            documentId: DOC_ID,
            versionNo: 1,
            state: "PUBLISHED",
            reviewStage: null,
            revision: 4,
            creatorActorRef: DEV_ID,
            initiatedByIdentityId: DEV_ID,
            createdAt: "2026-12-05T03:05:00Z",
            templateVersionId: null,
            sourceSha: "a".repeat(40),
            sourceTargetKind: "TRACKED_BRANCH",
            sourceTargetRef: "refs/heads/main",
            sourceComparisonSha: null,
            sourceConfigRevision: null,
            sourceCapturedAt: "2026-12-05T03:05:00Z",
            content: "# Payments API\n- POST /v1/refunds",
            contentFormat: "MARKDOWN",
            contentRef: null,
            contentRevisionNo: 1,
            editorIdentityId: DEV_ID,
            contentCreatedAt: "2026-12-05T03:05:00Z",
          },
        };
      }
      return {
        etag: `"${VER_2_ID}:1"`,
        data: {
          versionId: VER_2_ID,
          documentId: DOC_ID,
          versionNo: 2,
          state: "DRAFT",
          reviewStage: null,
          revision: 1,
          creatorActorRef: DEV_ID,
          initiatedByIdentityId: DEV_ID,
          createdAt: "2026-12-12T10:00:00Z",
          templateVersionId: null,
          sourceSha: COMMIT_SHA,
          sourceTargetKind: "TRACKED_BRANCH",
          sourceTargetRef: "refs/heads/main",
          sourceComparisonSha: null,
          sourceConfigRevision: null,
          sourceCapturedAt: "2026-12-12T10:00:00Z",
          content: "# Payments API\n- POST /v2/refunds with X-Request-Key",
          contentFormat: "MARKDOWN",
          contentRef: null,
          contentRevisionNo: 1,
          editorIdentityId: DEV_ID,
          contentCreatedAt: "2026-12-12T10:00:00Z",
        },
      };
    });

    vi.spyOn(authoringApi, "getVersionEvidence").mockResolvedValue({
      versionId: VER_2_ID,
      sourceBinding: {
        repositoryConnectionId: REPO_ID,
        targetKind: "TRACKED_BRANCH",
        targetRef: "refs/heads/main",
        headSha: COMMIT_SHA,
        comparisonSha: null,
        configRevision: "v1",
        capturedAt: "2026-12-12T10:00:00Z",
      },
      evidence: [
        {
          ref: "ev-file-1",
          kind: "MANUAL_DRAFT_SOURCE_FILE",
          sourceRef: `urn:livingdocs:s04:repository-connection:${REPO_ID}:commit:${COMMIT_SHA}:path:src%2Fmain%2Fjava%2Fcom%2Facme%2Fpayments%2FRefundController.java:blob:${BLOB_SHA}:symbol:createRefund`,
          artifactRef: null,
          attachedAt: "2026-12-12T10:00:00Z",
        },
      ],
      page: 0,
      size: 20,
      totalElements: 1,
    });

    vi.spyOn(authoringApi, "getDocumentSourceLinks").mockImplementation(async () => storedLinks);

    const replaceLinksSpy = vi
      .spyOn(authoringApi, "replaceDocumentSourceLinks")
      .mockImplementationOnce(async () => {
        throw new ApiProblemError({ status: 422, code: "SOURCE_PATH_NOT_FOUND" });
      })
      .mockImplementationOnce(async (_docId, payload) => {
        storedLinks = payload.links.map((item, idx) => ({
          id: `link-${idx + 1}`,
          documentId: DOC_ID,
          documentVersionId: VER_2_ID,
          sourcePath: item.sourcePath,
          symbol: item.symbol ?? null,
          sectionRef: item.sectionRef ?? null,
        }));
        return storedLinks;
      });

    vi.spyOn(githubIntegrationApi, "listRepositoryCommits").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      ref: "refs/heads/main",
      page: 0,
      size: 15,
      hasMore: false,
      items: [
        {
          sha: COMMIT_SHA,
          shortSha: COMMIT_SHA.slice(0, 7),
          messageHeadline: "feat(refunds): enforce X-Request-Key",
          authorName: "Alice",
          authorLogin: "alice",
          committedAt: "2026-12-12T10:00:00Z",
          parentShas: [],
        },
      ],
    });

    vi.spyOn(githubIntegrationApi, "getRepositoryCommit").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      sha: COMMIT_SHA,
      shortSha: COMMIT_SHA.slice(0, 7),
      messageHeadline: "feat(refunds): enforce X-Request-Key",
      authorName: "Alice",
      authorLogin: "alice",
      committedAt: "2026-12-12T10:00:00Z",
      parentShas: [],
      additions: 11,
      deletions: 3,
      totalFiles: 1,
      filesTruncated: false,
      files: [
        {
          path: "src/main/java/com/acme/payments/RefundController.java",
          previousPath: null,
          status: "modified",
          additions: 11,
          deletions: 3,
          blobSha: BLOB_SHA,
          patch: "@@ -42,2 +42,3 @@\n-@PostMapping(\"/v1/refunds\")\n+@PostMapping(\"/v2/refunds\")",
          patchTruncated: false,
        },
      ],
    });

    const createDraftSpy = vi.spyOn(authoringApi, "createDraft").mockResolvedValue({
      versionId: VER_2_ID,
      documentId: DOC_ID,
      versionNo: 2,
      state: "DRAFT",
      revision: 1,
      sourceSha: COMMIT_SHA,
      createdAt: "2026-12-12T10:00:00Z",
    });

    vi.spyOn(githubIntegrationApi, "listRepositoryPullRequests").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      state: "open",
      page: 0,
      size: 15,
      hasMore: false,
      items: [],
    });
    vi.spyOn(githubIntegrationApi, "getRepositoryPullRequest").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      number: 1,
      title: "PR #1",
      state: "open",
      headRef: "main",
      headSha: "b".repeat(40),
      baseRef: "main",
      baseSha: "a".repeat(40),
      authorLogin: "dev",
      updatedAt: "2026-12-05T03:00:00Z",
      draft: false,
      additions: 0,
      deletions: 0,
      changedFiles: 0,
      filesTruncated: false,
      files: [],
    });

    const user = await signInAuthor();

    await user.type(screen.getByLabelText("Open document by ID"), DOC_ID);
    await user.click(screen.getByRole("button", { name: "Open" }));
    expect(await screen.findByRole("heading", { name: "Payments API Guide" })).toBeInTheDocument();

    // Split Source Diff defaults to ON for editable DRAFT versions matching Design Gate View 2
    expect(
      await screen.findByRole("button", { name: "Split Source Diff: ON" }),
    ).toBeInTheDocument();
    expect(await screen.findByText(/Source Changes at bbbbbbb/i)).toBeInTheDocument();
    expect(await screen.findByText(/\+@PostMapping\("\/v2\/refunds"\)/)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Back to Documents" })).toBeInTheDocument();

    // Open 2-pane Create Draft dialog, pick file diff checkbox, and verify sourceLinks payload
    await user.click(screen.getAllByRole("button", { name: "New Draft" })[0]);
    const fileCheckbox = await screen.findByRole("checkbox", {
      name: "Link file src/main/java/com/acme/payments/RefundController.java",
    });
    await user.click(fileCheckbox);
    await user.type(
      screen.getByLabelText("Symbol for src/main/java/com/acme/payments/RefundController.java"),
      "createRefund",
    );
    await user.click(screen.getByRole("button", { name: "Create Draft" }));

    expect(createDraftSpy).toHaveBeenCalledWith(
      DOC_ID,
      expect.objectContaining({
        explicitSha: COMMIT_SHA,
        sourceLinks: [
          {
            sourcePath: "src/main/java/com/acme/payments/RefundController.java",
            symbol: "createRefund",
          },
        ],
      }),
      expect.any(String),
    );

    // Compare Versions tab
    await user.click(screen.getByRole("button", { name: "Compare Versions" }));
    expect(await screen.findByText("+1 lines · -1 lines")).toBeInTheDocument();
    expect(await screen.findByText(/\+ - POST \/v2\/refunds with X-Request-Key/)).toBeInTheDocument();

    // Evidence & Source Links tab: missing path error then successful verification
    await user.click(screen.getByRole("button", { name: "Evidence & Source Links" }));
    expect(await screen.findByText("Verified · eeeeeeee")).toBeInTheDocument();

    await user.type(screen.getByLabelText("Repository File Path"), "src/MissingFile.java");
    await user.click(screen.getByRole("button", { name: "Verify & Save Source Link" }));
    expect(
      await screen.findByText(
        "One or more linked source file paths were not found or cannot be read at the pinned commit.",
      ),
    ).toBeInTheDocument();

    await user.clear(screen.getByLabelText("Repository File Path"));
    await user.type(
      screen.getByLabelText("Repository File Path"),
      "src/main/java/com/acme/payments/RefundService.java",
    );
    await user.click(screen.getByRole("button", { name: "Verify & Save Source Link" }));
    expect(await screen.findByText("Verified source links saved.")).toBeInTheDocument();
    expect(replaceLinksSpy).toHaveBeenCalledTimes(2);

    // History & Attribution and Metadata tabs
    await user.click(screen.getByRole("button", { name: "History & Attribution" }));
    expect(await screen.findByRole("button", { name: "Selected" })).toBeInTheDocument();
    expect(screen.getAllByRole("button", { name: "Open" })).toHaveLength(2);

    await user.click(screen.getByRole("button", { name: "Metadata" }));
    expect(
      await screen.findByText("Document metadata is read-only in this workspace view."),
    ).toBeInTheDocument();
  }, 20_000);

  it("keeps Create Draft anchored to branch HEAD while inspecting an older commit diff", async () => {
    const HEAD_SHA = "c".repeat(40);
    const OLDER_SHA = "d".repeat(40);

    vi.spyOn(authoringApi, "getDocument").mockResolvedValue({
      documentId: DOC_ID,
      workspaceId: WS_ID,
      collectionId: COL_ID,
      repositoryConnectionId: REPO_ID,
      title: "Payments API Guide",
      ownershipRef: DEV_ID,
      status: "ACTIVE",
      createdAt: "2026-12-05T03:00:00Z",
      updatedAt: "2026-12-12T10:00:00Z",
      latestVersionId: null,
    });

    vi.spyOn(authoringApi, "getDocumentVersions").mockResolvedValue({
      documentId: DOC_ID,
      items: [],
      page: 0,
      size: 20,
      totalElements: 0,
    });

    vi.spyOn(githubIntegrationApi, "listRepositoryCommits").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      ref: "refs/heads/main",
      page: 0,
      size: 15,
      hasMore: false,
      items: [
        {
          sha: HEAD_SHA,
          shortSha: HEAD_SHA.slice(0, 7),
          messageHeadline: "feat(head): latest branch commit",
          authorName: "Alice",
          authorLogin: "alice",
          committedAt: "2026-12-12T11:00:00Z",
          parentShas: [OLDER_SHA],
        },
        {
          sha: OLDER_SHA,
          shortSha: OLDER_SHA.slice(0, 7),
          messageHeadline: "fix(old): earlier branch commit",
          authorName: "Bob",
          authorLogin: "bob",
          committedAt: "2026-12-11T10:00:00Z",
          parentShas: [],
        },
      ],
    });

    const getCommitSpy = vi
      .spyOn(githubIntegrationApi, "getRepositoryCommit")
      .mockImplementation(async (_repoId, sha) => ({
        repositoryConnectionId: REPO_ID,
        sha,
        shortSha: sha.slice(0, 7),
        messageHeadline:
          sha === OLDER_SHA ? "fix(old): earlier branch commit" : "feat(head): latest branch commit",
        authorName: sha === OLDER_SHA ? "Bob" : "Alice",
        authorLogin: sha === OLDER_SHA ? "bob" : "alice",
        committedAt: "2026-12-12T10:00:00Z",
        parentShas: [],
        additions: 2,
        deletions: 1,
        totalFiles: 1,
        filesTruncated: false,
        files: [
          {
            path: sha === OLDER_SHA ? "src/OldFile.java" : "src/HeadFile.java",
            previousPath: null,
            status: "modified",
            additions: 2,
            deletions: 1,
            blobSha: "e".repeat(40),
            patch:
              sha === OLDER_SHA
                ? "@@ -1,1 +1,1 @@\n-old\n+older-diff-line"
                : "@@ -1,1 +1,1 @@\n-head\n+head-diff-line",
            patchTruncated: false,
          },
        ],
      }));

    const createDraftSpy = vi.spyOn(authoringApi, "createDraft").mockResolvedValue({
      versionId: VER_ID,
      documentId: DOC_ID,
      versionNo: 1,
      state: "DRAFT",
      revision: 1,
      sourceSha: HEAD_SHA,
      createdAt: "2026-12-12T11:05:00Z",
    });

    vi.spyOn(githubIntegrationApi, "listRepositoryPullRequests").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      state: "open",
      page: 0,
      size: 15,
      hasMore: false,
      items: [],
    });
    vi.spyOn(githubIntegrationApi, "getRepositoryPullRequest").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      number: 1,
      title: "PR #1",
      state: "open",
      headRef: "main",
      headSha: "b".repeat(40),
      baseRef: "main",
      baseSha: "a".repeat(40),
      authorLogin: "dev",
      updatedAt: "2026-12-05T03:00:00Z",
      draft: false,
      additions: 0,
      deletions: 0,
      changedFiles: 0,
      filesTruncated: false,
      files: [],
    });

    const user = await signInAuthor();

    await user.type(screen.getByLabelText("Open document by ID"), DOC_ID);
    await user.click(screen.getByRole("button", { name: "Open" }));
    expect(await screen.findByRole("heading", { name: "Payments API Guide" })).toBeInTheDocument();

    await user.click(screen.getAllByRole("button", { name: "New Draft" })[0]);
    expect(await screen.findByText("HEAD")).toBeInTheDocument();
    expect(
      await screen.findByRole("checkbox", { name: "Link file src/HeadFile.java" }),
    ).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: /fix\(old\): earlier branch commit/i }));
    expect(
      await screen.findByRole("checkbox", { name: "Link file src/OldFile.java" }),
    ).toBeInTheDocument();
    expect(await screen.findByText(/\+older-diff-line/)).toBeInTheDocument();
    expect(
      await screen.findByText(
        /Viewing historical commit dddddddd for reference\. Draft creation remains anchored to branch HEAD \(cccccccc\)\./i,
      ),
    ).toBeInTheDocument();
    expect(getCommitSpy).toHaveBeenCalledWith(REPO_ID, OLDER_SHA, true, expect.any(AbortSignal));

    await user.click(screen.getByRole("button", { name: "Create Draft" }));

    expect(createDraftSpy).toHaveBeenCalledWith(
      DOC_ID,
      expect.objectContaining({
        targetKind: "TRACKED_BRANCH",
        targetRef: "refs/heads/main",
        explicitSha: HEAD_SHA,
      }),
      expect.any(String),
    );
  }, 20_000);

  it("supports ?documentId=&versionId= deep link and API-114 source revalidation on NEEDS_REVALIDATION", async () => {
    let versionState: authoringApi.DocumentState = "NEEDS_REVALIDATION";
    let versionRev = 3;

    vi.spyOn(authoringApi, "getDocument").mockResolvedValue({
      documentId: DOC_ID,
      workspaceId: WS_ID,
      collectionId: COL_ID,
      repositoryConnectionId: REPO_ID,
      title: "Deep Linked Guide",
      ownershipRef: DEV_ID,
      status: "ACTIVE",
      createdAt: "2026-12-05T03:00:00Z",
      updatedAt: "2026-12-12T10:00:00Z",
      latestVersionId: VER_ID,
    });
    vi.spyOn(authoringApi, "getDocumentVersions").mockImplementation(async () => ({
      documentId: DOC_ID,
      items: [
        {
          versionId: VER_ID,
          versionNo: 1,
          state: versionState,
          reviewStage: null,
          revision: versionRev,
          creatorActorRef: DEV_ID,
          createdAt: "2026-12-05T03:00:00Z",
        },
      ],
      page: 0,
      size: 20,
      totalElements: 1,
    }));
    vi.spyOn(authoringApi, "getDocumentVersion").mockImplementation(async () => ({
      etag: `"${VER_ID}:${versionRev}"`,
      data: {
        versionId: VER_ID,
        documentId: DOC_ID,
        versionNo: 1,
        state: versionState,
        reviewStage: null,
        revision: versionRev,
        creatorActorRef: DEV_ID,
        initiatedByIdentityId: DEV_ID,
        createdAt: "2026-12-05T03:00:00Z",
        templateVersionId: null,
        sourceSha: "c".repeat(40),
        sourceTargetKind: "TRACKED_BRANCH",
        sourceTargetRef: "refs/heads/main",
        sourceComparisonSha: null,
        sourceConfigRevision: "v1",
        sourceCapturedAt: "2026-12-05T03:00:00Z",
        content: "# Deep Linked Guide",
        contentFormat: "MARKDOWN",
        contentRef: null,
        contentRevisionNo: 1,
        editorIdentityId: DEV_ID,
        contentCreatedAt: "2026-12-05T03:00:00Z",
      },
    }));

    vi.spyOn(authoringApi, "getVersionEvidence").mockResolvedValue({
      versionId: VER_ID,
      sourceBinding: null,
      evidence: [],
      page: 0,
      size: 20,
      totalElements: 0,
    });
    vi.spyOn(authoringApi, "getDocumentSourceLinks").mockResolvedValue([]);
    vi.spyOn(githubIntegrationApi, "listRepositoryCommits").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      ref: "refs/heads/main",
      page: 0,
      size: 15,
      hasMore: false,
      items: [],
    });
    vi.spyOn(githubIntegrationApi, "getRepositoryCommit").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      sha: "c".repeat(40),
      shortSha: "ccccccc",
      messageHeadline: "chore: init",
      authorName: "Dev",
      authorLogin: "dev",
      committedAt: "2026-12-05T03:00:00Z",
      parentShas: [],
      additions: 0,
      deletions: 0,
      totalFiles: 0,
      filesTruncated: false,
      files: [],
    });
    vi.spyOn(githubIntegrationApi, "listRepositoryPullRequests").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      state: "open",
      page: 0,
      size: 15,
      hasMore: false,
      items: [],
    });
    vi.spyOn(githubIntegrationApi, "getRepositoryPullRequest").mockResolvedValue({
      repositoryConnectionId: REPO_ID,
      number: 1,
      title: "PR #1",
      state: "open",
      headRef: "main",
      headSha: "c".repeat(40),
      baseRef: "main",
      baseSha: "b".repeat(40),
      authorLogin: "dev",
      updatedAt: "2026-12-05T03:00:00Z",
      draft: false,
      additions: 0,
      deletions: 0,
      changedFiles: 0,
      filesTruncated: false,
      files: [],
    });

    const revalidateSpy = vi
      .spyOn(authoringApi, "revalidateDocumentVersion")
      .mockResolvedValueOnce({
        code: "DOCUMENT_REVALIDATION_BLOCKED",
        message: "Relevant impact found",
        etag: `"${VER_ID}:3"`,
        data: {
          revalidationId: "rev-1",
          documentVersionId: VER_ID,
          priorStage: "DRAFT",
          resultingState: "NEEDS_REVALIDATION",
          resultingReviewStage: null,
          outcome: "RELEVANT_IMPACT",
          evidenceStatus: "VERIFIED",
          evaluatedHeadSha: "d".repeat(40),
          revision: 3,
          checkedAt: "2026-12-12T12:00:00Z",
        },
      })
      .mockImplementationOnce(async () => {
        versionState = "DRAFT";
        versionRev = 4;
        return {
          code: "DOCUMENT_REVALIDATED",
          message: "Checkpoint restored",
          etag: `"${VER_ID}:4"`,
          data: {
            revalidationId: "rev-2",
            documentVersionId: VER_ID,
            priorStage: "DRAFT",
            resultingState: "DRAFT",
            resultingReviewStage: null,
            outcome: "NO_RELEVANT_IMPACT",
            evidenceStatus: "VERIFIED",
            evaluatedHeadSha: "e".repeat(40),
            revision: 4,
            checkedAt: "2026-12-12T12:05:00Z",
          },
        };
      });

    const user = await signInAuthor({
      initialEntries: [`/workspaces/${WS_ID}/documents?documentId=${DOC_ID}&versionId=${VER_ID}`],
    });

    expect(await screen.findByRole("heading", { name: "Deep Linked Guide" })).toBeInTheDocument();
    expect(await screen.findByText("Source changed — revalidation required")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Revalidate Source" }));
    expect(await screen.findByText(/Revalidation blocked at commit/i)).toBeInTheDocument();
    expect(screen.getByText("dddddddd")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Revalidate Source" }));
    expect(revalidateSpy).toHaveBeenCalledTimes(2);
    expect(
      await screen.findByText(/Source revalidated cleanly at eeeeeeee\. Workflow checkpoint restored\./i),
    ).toBeInTheDocument();
    expect(await screen.findByRole("button", { name: "Save Draft" })).toBeInTheDocument();
  }, 15_000);
});
