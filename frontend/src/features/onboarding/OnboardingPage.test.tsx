import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import type { AccessContext } from "@/api/authApi";
import { ApiProblemError } from "@/api/client/problem";
import * as tenantAdminApi from "@/api/tenantAdminApi";
import * as workspaceAdminApi from "@/api/workspaceAdminApi";
import { AppProviders } from "@/app/App";
import { AppRoutes } from "@/app/router";
import { clearSession } from "@/auth/session";

function renderApp(initialEntry = "/login") {
  return render(
    <AppProviders>
      <MemoryRouter initialEntries={[initialEntry]}>
        <AppRoutes />
      </MemoryRouter>
    </AppProviders>,
  );
}

async function signInAsUnassigned() {
  const unassignedCtx: AccessContext = {
    identityId: "11111111-1111-4111-8111-111111111111",
    tenantId: null,
    authzRevision: 0,
    evaluatedAt: "2026-12-05T03:00:00Z",
    tenantRoles: [],
    tenantPermissions: [],
    workspaceGrants: [],
  };

  vi.spyOn(authApi, "loginWithPassword").mockResolvedValue({
    accessToken: "jwt-user",
    tokenType: "Bearer",
    expiresIn: 900,
  });
  const fetchCtxSpy = vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(unassignedCtx);

  renderApp("/login");
  const user = userEvent.setup();
  await user.type(screen.getByLabelText("Email"), "newdev@livingdocs.io");
  await user.type(screen.getByLabelText("Password"), "ValidPassword-1234");
  await user.click(screen.getByRole("button", { name: "Sign in" }));

  return { user, fetchCtxSpy };
}

describe("OnboardingPage pending invitations", () => {
  afterEach(() => {
    clearSession();
    vi.restoreAllMocks();
  });

  it("displays pending invitations and redirects after accepting an invitation", async () => {
    vi.spyOn(tenantAdminApi, "listOwnInvitations").mockResolvedValue([
      {
        invitationId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
        tenantId: "22222222-2222-4222-8222-222222222222",
        status: "PENDING",
        expiresAt: "2026-12-12T00:00:00Z",
      },
    ]);
    vi.spyOn(tenantAdminApi, "acceptInvitation").mockResolvedValue({
      membershipId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
    });
    vi.spyOn(workspaceAdminApi, "listWorkspaces").mockResolvedValue({
      items: [],
      page: 0,
      size: 100,
      totalElements: 0,
    });

    const { user, fetchCtxSpy } = await signInAsUnassigned();

    expect(await screen.findByText("Pending Invitations")).toBeInTheDocument();
    const acceptButton = await screen.findByRole("button", { name: "Accept Invitation" });

    fetchCtxSpy.mockResolvedValueOnce({
      identityId: "11111111-1111-4111-8111-111111111111",
      tenantId: "22222222-2222-4222-8222-222222222222",
      authzRevision: 1,
      evaluatedAt: "2026-12-05T03:05:00Z",
      tenantRoles: [],
      tenantPermissions: [],
      workspaceGrants: [
        {
          workspaceId: "33333333-3333-4333-8333-333333333333",
          roles: ["DEVELOPER"],
          permissions: ["WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_AUTHOR"],
          repositoryIds: [],
          repositoryGrantStatuses: [],
        },
      ],
    });

    await user.click(acceptButton);

    expect(tenantAdminApi.acceptInvitation).toHaveBeenCalledWith(
      "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
    );
    expect(await screen.findByRole("heading", { name: "Workspace Overview" })).toBeInTheDocument();
  });

  it("shows a clean error alert when accepting an expired or unavailable invitation", async () => {
    vi.spyOn(tenantAdminApi, "listOwnInvitations").mockResolvedValue([
      {
        invitationId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
        tenantId: "22222222-2222-4222-8222-222222222222",
        status: "PENDING",
        expiresAt: "2026-12-12T00:00:00Z",
      },
    ]);
    vi.spyOn(tenantAdminApi, "acceptInvitation").mockRejectedValue(
      new ApiProblemError({ status: 403, code: "INVITATION_NOT_AVAILABLE" }),
    );

    const { user } = await signInAsUnassigned();
    const acceptButton = await screen.findByRole("button", { name: "Accept Invitation" });
    await user.click(acceptButton);

    expect(
      await screen.findByText("This invitation is no longer active or has expired."),
    ).toBeInTheDocument();
  });
});
