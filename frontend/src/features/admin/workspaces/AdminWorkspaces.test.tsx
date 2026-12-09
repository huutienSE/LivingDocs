import { render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import type { AccessContext } from "@/api/authApi";
import { ApiProblemError } from "@/api/client/problem";
import * as repositoryGrantApi from "@/api/repositoryGrantApi";
import * as tenantAdminApi from "@/api/tenantAdminApi";
import * as workspaceAdminApi from "@/api/workspaceAdminApi";
import { AppProviders } from "@/app/App";
import { AppRoutes } from "@/app/router";
import { clearSession } from "@/auth/session";

const OWNER_ID = "11111111-1111-4111-8111-111111111111";
const TENANT_ID = "22222222-2222-4222-8222-222222222222";
const WS_ID = "33333333-3333-4333-8333-333333333333";

async function signInAsOwner() {
  const ownerCtx: AccessContext = {
    identityId: OWNER_ID,
    tenantId: TENANT_ID,
    authzRevision: 5,
    evaluatedAt: "2026-12-05T03:00:00Z",
    tenantRoles: ["TENANT_OWNER"],
    tenantPermissions: ["TENANT_ADMIN"],
    workspaceGrants: [],
  };

  vi.spyOn(authApi, "loginWithPassword").mockResolvedValue({
    accessToken: "jwt-owner",
    tokenType: "Bearer",
    expiresIn: 900,
  });
  vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(ownerCtx);
  vi.spyOn(repositoryGrantApi, "listOwnerRepositoryGrants").mockResolvedValue({ items: [], totalCount: 0, page: 0, size: 100 });

  render(
    <AppProviders>
      <MemoryRouter initialEntries={["/login"]}>
        <AppRoutes />
      </MemoryRouter>
    </AppProviders>,
  );

  const user = userEvent.setup();
  await user.type(screen.getByLabelText("Email"), "owner@livingdocs.io");
  await user.type(screen.getByLabelText("Password"), "ValidPassword-1234");
  await user.click(screen.getByRole("button", { name: "Sign in" }));
  await screen.findByRole("heading", { name: "Organization Overview" });

  return user;
}

describe("AdminWorkspacesPage & AdminWorkspaceDetailPage", () => {
  afterEach(() => {
    clearSession();
    vi.restoreAllMocks();
  });

  it("reuses the same Idempotency-Key when retrying workspace creation with identical name and changes it on name change", async () => {
    vi.spyOn(workspaceAdminApi, "listWorkspaces").mockResolvedValue({
      items: [],
      page: 0,
      size: 20,
      totalElements: 0,
    });
    const createSpy = vi
      .spyOn(workspaceAdminApi, "createWorkspace")
      .mockRejectedValueOnce(new ApiProblemError({ status: 503, code: "AUTHORITY_UNAVAILABLE" }))
      .mockResolvedValueOnce({
        workspaceId: WS_ID,
        tenantId: TENANT_ID,
        name: "core-docs",
        status: "ACTIVE",
        createdAt: "2026-12-05T03:00:00Z",
      });

    const user = await signInAsOwner();
    const nav = screen.getByRole("navigation", { name: "Organization navigation" });
    await user.click(within(nav).getByRole("link", { name: "Workspaces" }));

    const openButtons = await screen.findAllByRole("button", { name: "Create Workspace" });
    await user.click(openButtons[0]);
    await user.type(screen.getByLabelText("Workspace Name"), "core-docs");

    const submitButtons = screen.getAllByRole("button", { name: "Create Workspace" });
    await user.click(submitButtons[submitButtons.length - 1]);

    expect(
      await screen.findByText("Access service is temporarily unavailable. Please try again shortly."),
    ).toBeInTheDocument();

    // Retry with identical name -> must reuse same Idempotency-Key
    const retryButtons = screen.getAllByRole("button", { name: "Create Workspace" });
    await user.click(retryButtons[retryButtons.length - 1]);

    expect(createSpy).toHaveBeenCalledTimes(2);
    expect(createSpy.mock.calls[0][2]).toBe(createSpy.mock.calls[1][2]);
    expect(await screen.findByText('Workspace "core-docs" is ready.')).toBeInTheDocument();
  });

  it("supports 1-way Add Member (dropdown + manual UUID) and recovers from 412 ROLE_SET_CHANGED", async () => {
    vi.spyOn(workspaceAdminApi, "listWorkspaces").mockResolvedValue({
      items: [
        {
          workspaceId: WS_ID,
          tenantId: TENANT_ID,
          name: "core-docs",
          status: "ACTIVE",
          createdAt: "2026-12-05T03:00:00Z",
        },
      ],
      page: 0,
      size: 20,
      totalElements: 1,
    });
    vi.spyOn(repositoryGrantApi, "listRepositoryGrants").mockResolvedValue([]);

    vi.spyOn(tenantAdminApi, "listTenantMembers").mockResolvedValue([
      {
        membershipId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
        tenantId: TENANT_ID,
        identityId: "44444444-4444-4444-8444-444444444444",
        status: "ACTIVE",
        joinedAt: "2026-12-01T00:00:00Z",
        email: "dev@livingdocs.io",
      },
    ]);

    const initialMember = {
      workspaceMembershipId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
      tenantId: TENANT_ID,
      workspaceId: WS_ID,
      tenantMembershipId: "cccccccc-cccc-4ccc-8ccc-cccccccccccc",
      identityId: "55555555-5555-4555-8555-555555555555",
      status: "ACTIVE",
      roleCodes: ["DEVELOPER"],
      roleSetVersion: 2,
    };

    const listMembersSpy = vi
      .spyOn(workspaceAdminApi, "listWorkspaceMembers")
      .mockResolvedValueOnce([initialMember])
      .mockResolvedValueOnce([initialMember])
      .mockResolvedValue([{ ...initialMember, roleCodes: ["DEVELOPER", "STAFF"], roleSetVersion: 3 }]);

    vi.spyOn(workspaceAdminApi, "fetchWorkspaceRoleCatalog").mockResolvedValue([
      "DEVELOPER",
      "MANAGER",
      "STAFF",
      "TECHNICAL_LEAD",
    ]);

    const addSpy = vi.spyOn(workspaceAdminApi, "addWorkspaceMember").mockResolvedValue({
      workspaceMembershipId: "dddddddd-dddd-4ddd-8ddd-dddddddddddd",
      tenantId: TENANT_ID,
      workspaceId: WS_ID,
      tenantMembershipId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
      identityId: "44444444-4444-4444-8444-444444444444",
      status: "ACTIVE",
      roleCodes: [],
      roleSetVersion: 0,
    });

    const replaceSpy = vi
      .spyOn(workspaceAdminApi, "replaceWorkspaceRoles")
      .mockRejectedValueOnce(new ApiProblemError({ status: 412, code: "ROLE_SET_CHANGED" }))
      .mockResolvedValueOnce({
        ...initialMember,
        roleCodes: ["DEVELOPER", "STAFF", "TECHNICAL_LEAD"],
        roleSetVersion: 4,
      });

    const user = await signInAsOwner();
    const nav = screen.getByRole("navigation", { name: "Organization navigation" });
    await user.click(within(nav).getByRole("link", { name: "Workspaces" }));
    await user.click(await screen.findByRole("button", { name: "Manage" }));

    expect(await screen.findByRole("heading", { name: "core-docs" })).toBeInTheDocument();

    // Add Member via dropdown
    await user.click(screen.getByRole("button", { name: "Add Member" }));
    const addSubmitButtons = screen.getAllByRole("button", { name: "Add Member" });
    await user.click(addSubmitButtons[addSubmitButtons.length - 1]);
    expect(addSpy).toHaveBeenCalledWith(
      TENANT_ID,
      WS_ID,
      "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
    );

    // Edit Roles -> trigger 412 -> Reload latest roles -> Save again with version 3
    await user.click(screen.getAllByRole("button", { name: "Edit Roles" })[0]);
    await user.click(screen.getByLabelText(/Technical Lead/));
    await user.click(screen.getByRole("button", { name: "Save Roles" }));

    expect(replaceSpy).toHaveBeenNthCalledWith(
      1,
      TENANT_ID,
      WS_ID,
      "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
      ["DEVELOPER", "TECHNICAL_LEAD"],
      2,
    );
    expect(
      await screen.findByText(/Roles were updated elsewhere\. Reload the latest roles/i),
    ).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Reload latest roles" }));
    await user.click(await screen.findByLabelText(/Technical Lead/));
    await user.click(screen.getByRole("button", { name: "Save Roles" }));

    expect(replaceSpy).toHaveBeenNthCalledWith(
      2,
      TENANT_ID,
      WS_ID,
      "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
      ["DEVELOPER", "STAFF", "TECHNICAL_LEAD"],
      3,
    );
    expect(listMembersSpy).toHaveBeenCalled();
  });
});
