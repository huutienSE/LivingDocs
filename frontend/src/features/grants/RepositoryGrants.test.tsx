import { cleanup, render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import type { AccessContext } from "@/api/authApi";
import { ApiProblemError } from "@/api/client/problem";
import * as githubIntegrationApi from "@/api/githubIntegrationApi";
import * as repositoryGrantApi from "@/api/repositoryGrantApi";
import * as workspaceAdminApi from "@/api/workspaceAdminApi";
import { AppProviders } from "@/app/App";
import { AppRoutes } from "@/app/router";
import { clearSession } from "@/auth/session";

const OWNER_ID = "11111111-1111-4111-8111-111111111111";
const LEAD_ID = "99999999-9999-4999-8999-999999999999";
const TENANT_ID = "22222222-2222-4222-8222-222222222222";
const WS_ID = "33333333-3333-4333-8333-333333333333";

async function signInWithContext(ctx: AccessContext) {
  vi.spyOn(authApi, "loginWithPassword").mockResolvedValue({
    accessToken: "jwt-token",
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
  await user.type(screen.getByLabelText("Email"), "user@livingdocs.io");
  await user.type(screen.getByLabelText("Password"), "ValidPassword-1234");
  await user.click(screen.getByRole("button", { name: "Sign in" }));

  return user;
}

describe("AdminGrantsPage & WorkspaceRepositoriesPage", () => {
  afterEach(() => {
    cleanup();
    clearSession();
    vi.restoreAllMocks();
  });

  it("enforces all 3 layers of G-04 self-verification guard without kicking owner out of /admin/grants", async () => {
    const workspaceList = vi.spyOn(workspaceAdminApi, "listWorkspaces").mockRejectedValue(
      new ApiProblemError({ status: 403, code: "FORBIDDEN" }),
    );
    const workspacePage = {
      items: [
        {
          workspaceId: WS_ID,
          tenantId: TENANT_ID,
          name: "core-platform-docs",
          status: "ACTIVE",
          createdAt: "2026-12-05T02:00:00Z",
        },
      ],
      page: 0,
      size: 100,
      totalElements: 1,
    };

    vi.spyOn(workspaceAdminApi, "listWorkspaceMembers").mockResolvedValue([
      {
        workspaceMembershipId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
        tenantId: TENANT_ID,
        workspaceId: WS_ID,
        tenantMembershipId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
        identityId: OWNER_ID,
        status: "ACTIVE",
        roleCodes: ["TECHNICAL_LEAD"],
        roleSetVersion: 0,
      },
    ]);

    const ownerList = vi.spyOn(repositoryGrantApi, "listOwnerRepositoryGrants").mockResolvedValue({
      page: 0,
      size: 100,
      totalCount: 3,
      items: [
      {
        grantId: "gr-pre-disabled",
        tenantId: TENANT_ID,
        workspaceId: WS_ID,
        workspaceMembershipId: "wm-lead-1",
        memberEmail: "lead@livingdocs.io",
        repositoryConnectionId: "cccccccc-cccc-4ccc-8ccc-cccccccccccc",
        status: "ACTIVE",
        verificationStatus: "PENDING",
        verificationSource: null,
        effectiveReason: "GRANT_NOT_VERIFIED",
        effective: false,
        verifiedBindingRevision: null,
        verifiedAt: null,
        endedAt: null,
        operatorIdentityId: OWNER_ID,
        provenance: "Backend specification docs",
      },
      {
        grantId: "gr-prior-session-self",
        tenantId: TENANT_ID,
        workspaceId: WS_ID,
        workspaceMembershipId: "wm-owner-prev",
        repositoryConnectionId: "dddddddd-dddd-4ddd-8ddd-dddddddddddd",
        status: "ACTIVE",
        verificationStatus: "PENDING",
        verificationSource: null,
        effectiveReason: "GRANT_NOT_VERIFIED",
        effective: false,
        verifiedBindingRevision: null,
        verifiedAt: null,
        endedAt: null,
      },
      {
        grantId: "gr-verifiable",
        tenantId: TENANT_ID,
        workspaceId: WS_ID,
        workspaceMembershipId: "wm-lead-2",
        repositoryConnectionId: "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee",
        status: "ACTIVE",
        verificationStatus: "PENDING",
        verificationSource: null,
        effectiveReason: "GRANT_NOT_VERIFIED",
        effective: false,
        verifiedBindingRevision: null,
        verifiedAt: null,
        endedAt: null,
        operatorIdentityId: LEAD_ID,
      },
      ],
    });

    const verifySpy = vi
      .spyOn(repositoryGrantApi, "verifyRepositoryGrant")
      .mockRejectedValueOnce(
        new ApiProblemError({ status: 403, code: "SELF_VERIFICATION_DENIED" }),
      );

    const user = await signInWithContext({
      identityId: OWNER_ID,
      tenantId: TENANT_ID,
      authzRevision: 5,
      evaluatedAt: "2026-12-05T03:00:00Z",
      tenantRoles: ["TENANT_OWNER"],
      tenantPermissions: ["TENANT_ADMIN"],
      workspaceGrants: [],
    });

    await screen.findByRole("heading", { name: "Organization Overview" });
    const nav = screen.getByRole("navigation", { name: "Organization navigation" });
    await user.click(within(nav).getByRole("link", { name: /^Access Queue/ }));
    await screen.findByRole("heading", { name: "Repository Access Queue" });

    // Layer 1: operatorIdentityId === OWNER_ID -> pre-disabled
    const rows = await screen.findAllByRole("row");
    // rows[0] is header, rows[1] is gr-pre-disabled, rows[2] is gr-prior-session-self
    expect(within(rows[1]).getByRole("button", { name: "Verify" })).toBeDisabled();
    expect(within(rows[1]).getByText("Requires another owner")).toBeInTheDocument();
    expect(within(rows[1]).getByText("lead@livingdocs.io")).toBeInTheDocument();
    expect(within(rows[1]).queryByText("YOU")).not.toBeInTheDocument();
    expect(within(rows[1]).getByRole("cell", { name: "Workspace 33333333" })).toBeInTheDocument();
    expect(within(rows[1]).getByText("Active")).toBeInTheDocument();
    expect(within(rows[1]).getByText("Pending")).toBeInTheDocument();
    expect(ownerList).toHaveBeenCalledWith(TENANT_ID, 0, 100, expect.any(AbortSignal));

    // Layer 3: clicking Verify on prior-session self request returns 403 SELF_VERIFICATION_DENIED -> disables row without leaving /admin/grants
    const row2Verify = within(rows[2]).getByRole("button", { name: "Verify" });
    expect(row2Verify).toBeEnabled();
    await user.click(row2Verify);

    expect(verifySpy).toHaveBeenCalledWith(TENANT_ID, WS_ID, "gr-prior-session-self");
    expect(
      await screen.findByText(
        "You cannot verify your own repository access request. Ask another owner.",
      ),
    ).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Repository Access Queue" })).toBeInTheDocument();
    expect(within(rows[2]).getByRole("button", { name: "Verify" })).toBeDisabled();

    // Layer 2: submitting a new request in-session immediately marks it self-requested
    vi.spyOn(repositoryGrantApi, "requestRepositoryGrant").mockResolvedValue({
      grantId: "gr-new-in-session",
      tenantId: TENANT_ID,
      workspaceId: WS_ID,
      workspaceMembershipId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
      repositoryConnectionId: "ffffffff-ffff-4fff-8fff-ffffffffffff",
      status: "ACTIVE",
      verificationStatus: "PENDING",
      verificationSource: null,
      effectiveReason: "GRANT_NOT_VERIFIED",
      effective: false,
      verifiedBindingRevision: null,
      verifiedAt: null,
      endedAt: null,
    });

    workspaceList.mockResolvedValue(workspacePage);
    await user.click(within(nav).getByRole("link", { name: /^Overview/ }));
    await screen.findByRole("heading", { name: "Organization Overview" });
    await user.click(within(nav).getByRole("link", { name: /^Access Queue/ }));
    await screen.findByRole("heading", { name: "Repository Access Queue" });
    expect((await screen.findAllByRole("cell", { name: "core-platform-docs" })).length).toBeGreaterThan(0);
    await user.click(screen.getByRole("button", { name: "New Request" }));
    expect(screen.getByText(/You cannot verify your own request/)).toBeInTheDocument();
    expect(screen.queryByRole("checkbox", { name: /another workspace member/ })).not.toBeInTheDocument();
    await user.type(
      screen.getByLabelText("Repository Connection ID"),
      "ffffffff-ffff-4fff-8fff-ffffffffffff",
    );
    await user.type(
      screen.getByLabelText("Reason for Access"),
      "Need repository access to author living documentation.",
    );
    await user.click(screen.getByRole("button", { name: "Submit Request" }));

    expect(
      await screen.findByText(/Repository access request created as pending/i),
    ).toBeInTheDocument();
  });

  it("uses Access Context for the technical lead's first request and supports revocation", async () => {
    vi.spyOn(githubIntegrationApi, "getGitHubAuthorization").mockRejectedValue(
      new ApiProblemError({ status: 503, code: "GITHUB_AUTHORIZATION_CONFIG_UNAVAILABLE" }),
    );
    vi.spyOn(githubIntegrationApi, "listAllWorkspaceRepositoryConnections").mockResolvedValue([]);
    vi.spyOn(repositoryGrantApi, "listRepositoryGrants").mockResolvedValueOnce([]).mockResolvedValue([
      {
        grantId: "gr-1",
        tenantId: TENANT_ID,
        workspaceId: WS_ID,
        workspaceMembershipId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
        repositoryConnectionId: "cccccccc-cccc-4ccc-8ccc-cccccccccccc",
        status: "ACTIVE",
        verificationStatus: "PENDING",
        verificationSource: null,
        effectiveReason: "GRANT_NOT_VERIFIED",
        effective: false,
        verifiedBindingRevision: null,
        verifiedAt: null,
        endedAt: null,
      },
    ]);
    const reqSpy = vi.spyOn(repositoryGrantApi, "requestRepositoryGrant").mockResolvedValue({
      grantId: "gr-2",
      tenantId: TENANT_ID,
      workspaceId: WS_ID,
      workspaceMembershipId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
      repositoryConnectionId: "dddddddd-dddd-4ddd-8ddd-dddddddddddd",
      status: "ACTIVE",
      verificationStatus: "PENDING",
      verificationSource: null,
      effectiveReason: "GRANT_NOT_VERIFIED",
      effective: false,
      verifiedBindingRevision: null,
      verifiedAt: null,
      endedAt: null,
    });
    const revokeSpy = vi.spyOn(repositoryGrantApi, "revokeRepositoryGrant").mockResolvedValue({
      grantId: "gr-1",
      tenantId: TENANT_ID,
      workspaceId: WS_ID,
      workspaceMembershipId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
      repositoryConnectionId: "cccccccc-cccc-4ccc-8ccc-cccccccccccc",
      status: "REVOKED",
      verificationStatus: "PENDING",
      verificationSource: null,
      effectiveReason: "GRANT_REVOKED",
      effective: false,
      verifiedBindingRevision: null,
      verifiedAt: null,
      endedAt: "2026-12-05T03:10:00Z",
    });

    const user = await signInWithContext({
      identityId: LEAD_ID,
      tenantId: TENANT_ID,
      authzRevision: 2,
      evaluatedAt: "2026-12-05T03:00:00Z",
      tenantRoles: [],
      tenantPermissions: [],
      workspaceGrants: [
        {
          workspaceId: WS_ID,
          workspaceName: "Platform",
          workspaceMembershipId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
          roles: ["TECHNICAL_LEAD"],
          permissions: ["WORKSPACE_VIEW", "DOCUMENT_READ", "REPOSITORY_CONNECT"],
          repositoryIds: [],
          repositoryGrantStatuses: [],
        },
      ],
    });

    await screen.findByRole("heading", { name: "Workspace Overview" });
    await user.click(screen.getByRole("link", { name: "Repositories" }));
    await screen.findByRole("heading", { name: "Repositories" });

    await user.click(screen.getByRole("button", { name: "Request Access" }));

    expect(screen.queryByLabelText("Workspace Member")).not.toBeInTheDocument();

    await user.type(
      screen.getByLabelText("Repository Connection ID"),
      "dddddddd-dddd-4ddd-8ddd-dddddddddddd",
    );
    await user.type(
      screen.getByLabelText("Reason for Access"),
      "Requesting access for technical documentation workflows.",
    );
    await user.click(screen.getByRole("button", { name: "Submit Request" }));

    expect(reqSpy).toHaveBeenCalledWith(
      TENANT_ID,
      WS_ID,
      {
        workspaceMembershipId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
        repositoryConnectionId: "dddddddd-dddd-4ddd-8ddd-dddddddddddd",
        provenance: "Requesting access for technical documentation workflows.",
      },
      expect.any(String),
    );

    expect(await screen.findByText("Active")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Revoke" }));
    await user.click(screen.getByRole("button", { name: "Confirm Revoke" }));
    expect(await screen.findByText("Repository access grant revoked.")).toBeInTheDocument();
    expect(revokeSpy).toHaveBeenCalledWith(TENANT_ID, WS_ID, "gr-1");
  });

  it.each([false, true])("selects repository and submits the correct membership (delegated=%s)", async (delegated) => {
    const target = delegated ? "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb" : "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    vi.spyOn(githubIntegrationApi, "getGitHubAuthorization").mockRejectedValue(
      new ApiProblemError({ status: 503, code: "GITHUB_AUTHORIZATION_CONFIG_UNAVAILABLE" }),
    );
    vi.spyOn(githubIntegrationApi, "listAllWorkspaceRepositoryConnections").mockResolvedValue([
      {
        repositoryConnectionId: "cccccccc-cccc-4ccc-8ccc-cccccccccccc",
        repositoryFullName: "acme/docs-repo",
        defaultBranch: "main",
        status: "ACTIVE",
      },
    ]);
    vi.spyOn(repositoryGrantApi, "listRepositoryGrants").mockResolvedValue([]);
    const reqSpy = vi.spyOn(repositoryGrantApi, "requestRepositoryGrant").mockResolvedValue({
      grantId: "gr-select",
      tenantId: TENANT_ID,
      workspaceId: WS_ID,
      workspaceMembershipId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
      repositoryConnectionId: "dddddddd-dddd-4ddd-8ddd-dddddddddddd",
      status: "ACTIVE",
      verificationStatus: "PENDING",
      verificationSource: null,
      effectiveReason: "GRANT_NOT_VERIFIED",
      effective: false,
      verifiedBindingRevision: null,
      verifiedAt: null,
      endedAt: null,
    });

    const user = await signInWithContext({
      identityId: LEAD_ID,
      tenantId: TENANT_ID,
      authzRevision: 2,
      evaluatedAt: "2026-12-05T03:00:00Z",
      tenantRoles: [],
      tenantPermissions: [],
      workspaceGrants: [
        {
          workspaceId: WS_ID,
          workspaceName: "Platform",
          workspaceMembershipId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
          roles: ["TECHNICAL_LEAD"],
          permissions: ["WORKSPACE_VIEW", "DOCUMENT_READ", "REPOSITORY_CONNECT"],
          repositoryIds: [],
          repositoryGrantStatuses: [],
        },
      ],
    });

    await screen.findByRole("heading", { name: "Workspace Overview" });
    await user.click(screen.getByRole("link", { name: "Repositories" }));
    await screen.findByRole("heading", { name: "Repositories" });

    const requestButtons = screen.getAllByRole("button", { name: "Request Access" });
    await user.click(requestButtons[0]);
    const toggle = screen.getByRole("checkbox", { name: /another workspace member/ });
    await user.click(toggle);
    const input = screen.getByLabelText("Workspace Member");
    expect(input).toHaveValue("");
    await user.type(input, "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
    if (!delegated) await user.click(toggle);

    const repoSelect = await screen.findByLabelText("Repository Connection ID");
    expect(repoSelect.tagName).toBe("SELECT");
    expect(repoSelect).toHaveValue("cccccccc-cccc-4ccc-8ccc-cccccccccccc");
    expect(screen.getByRole("option", { name: "acme/docs-repo (cccccccc)" })).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Enter connection ID manually" }));
    const repoInput = screen.getByLabelText("Repository Connection ID");
    expect(repoInput.tagName).toBe("INPUT");
    await user.type(repoInput, "dddddddd-dddd-4ddd-8ddd-dddddddddddd");
    await user.type(
      screen.getByLabelText("Reason for Access"),
      "Requesting manual repository access fallback verification.",
    );
    await user.click(screen.getByRole("button", { name: "Submit Request" }));

    expect(reqSpy).toHaveBeenCalledWith(
      TENANT_ID,
      WS_ID,
      {
        workspaceMembershipId: target,
        repositoryConnectionId: "dddddddd-dddd-4ddd-8ddd-dddddddddddd",
        provenance: "Requesting manual repository access fallback verification.",
      },
      expect.any(String),
    );
  });
});
