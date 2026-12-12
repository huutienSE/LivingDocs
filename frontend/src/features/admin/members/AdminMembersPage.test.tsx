import { render, screen, waitFor, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import * as repositoryGrantApi from "@/api/repositoryGrantApi";
import type { AccessContext } from "@/api/authApi";
import { ApiProblemError } from "@/api/client/problem";
import * as tenantAdminApi from "@/api/tenantAdminApi";
import * as workspaceAdminApi from "@/api/workspaceAdminApi";
import { AppProviders } from "@/app/App";
import { AppRoutes } from "@/app/router";
import { clearSession } from "@/auth/session";

const OWNER_ID = "11111111-1111-4111-8111-111111111111";
const TENANT_ID = "22222222-2222-4222-8222-222222222222";

async function signInAsOwnerAndOpenMembers() {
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
  vi.spyOn(workspaceAdminApi, "listWorkspaces").mockResolvedValue({
    items: [],
    page: 0,
    size: 100,
    totalElements: 0,
  });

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
  const nav = screen.getByRole("navigation", { name: "Organization navigation" });
  await user.click(within(nav).getByRole("link", { name: "Members" }));
  await screen.findByRole("heading", { name: "Members" });

  return user;
}

describe("AdminMembersPage", () => {
  afterEach(() => {
    clearSession();
    vi.restoreAllMocks();
  });

  it("renders short ID fallback and email when available, sends 202 invite/cancel, and disables self-removal", async () => {
    const invitations = vi.spyOn(tenantAdminApi, "listOwnerInvitations").mockResolvedValue({
      page: 0,
      size: 100,
      totalCount: 2,
      items: [
        {
          invitationId: "pending",
          tenantId: TENANT_ID,
          recipientEmail: "teammate@livingdocs.io",
          status: "PENDING",
          createdAt: "2026-12-01T00:00:00Z",
          expiresAt: "2099-12-02T00:00:00Z",
        },
        {
          invitationId: "expired",
          tenantId: TENANT_ID,
          recipientEmail: "expired@livingdocs.io",
          status: "PENDING",
          createdAt: "2020-12-01T00:00:00Z",
          expiresAt: "2020-12-02T00:00:00Z",
        },
      ],
    });
    vi.spyOn(tenantAdminApi, "listTenantMembers").mockResolvedValue([
      {
        membershipId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
        tenantId: TENANT_ID,
        identityId: OWNER_ID,
        status: "ACTIVE",
        joinedAt: "2026-12-01T00:00:00Z",
      },
      {
        membershipId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
        tenantId: TENANT_ID,
        identityId: "33333333-3333-4333-8333-333333333333",
        status: "ACTIVE",
        joinedAt: "2026-12-02T00:00:00Z",
        email: "lead@livingdocs.io",
      },
    ]);
    vi.spyOn(tenantAdminApi, "inviteTenantMember").mockResolvedValue();
    vi.spyOn(tenantAdminApi, "cancelTenantInvitation").mockResolvedValue();

    const user = await signInAsOwnerAndOpenMembers();

    expect(await screen.findByText("Member 11111111")).toBeInTheDocument();
    expect(screen.getByText("lead@livingdocs.io")).toBeInTheDocument();
    const expiredRow = screen.getByRole("row", { name: /expired@livingdocs.io/ });
    expect(within(expiredRow).getByText("Expired")).toBeInTheDocument();
    expect(within(expiredRow).queryByRole("button", { name: "Cancel Invite" })).not.toBeInTheDocument();

    const removeButtons = screen.getAllByRole("button", { name: "Remove" });
    expect(removeButtons[0]).toBeDisabled();
    expect(removeButtons[1]).toBeEnabled();

    await user.click(screen.getByRole("button", { name: "Invite Member" }));
    await user.type(screen.getByLabelText("Email"), "teammate@livingdocs.io");
    await user.click(screen.getByRole("button", { name: "Send Invitation" }));

    expect(tenantAdminApi.inviteTenantMember).toHaveBeenCalledWith(
      TENANT_ID,
      "teammate@livingdocs.io",
    );
    expect(
      await screen.findByText(/Invitation request submitted/i),
    ).toBeInTheDocument();
    await waitFor(() => expect(invitations).toHaveBeenCalledTimes(2));

    await user.click(screen.getByRole("button", { name: "Cancel Invite" }));
    await user.click(screen.getByRole("button", { name: "Cancel Invitation" }));

    expect(tenantAdminApi.cancelTenantInvitation).toHaveBeenCalledWith(
      TENANT_ID,
      "teammate@livingdocs.io",
    );
    expect(await screen.findByText(/Cancellation request submitted/i)).toBeInTheDocument();
    await waitFor(() => expect(invitations).toHaveBeenCalledTimes(3));
  });

  it("displays conflict message when removing a member violates owner invariants", async () => {
    vi.spyOn(tenantAdminApi, "listOwnerInvitations").mockResolvedValue({
      items: [], totalCount: 0, page: 0, size: 100,
    });
    vi.spyOn(tenantAdminApi, "listTenantMembers").mockResolvedValue([
      {
        membershipId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
        tenantId: TENANT_ID,
        identityId: "33333333-3333-4333-8333-333333333333",
        status: "ACTIVE",
        joinedAt: "2026-12-02T00:00:00Z",
      },
    ]);
    vi.spyOn(tenantAdminApi, "revokeTenantMember").mockRejectedValue(
      new ApiProblemError({ status: 409, code: "ADMIN_CONFLICT" }),
    );

    const user = await signInAsOwnerAndOpenMembers();
    await user.click(await screen.findByRole("button", { name: "Remove" }));
    await user.click(screen.getByRole("button", { name: "Confirm Remove" }));

    expect(
      await screen.findByText(
        "This change conflicts with the current organization or membership state. Refresh and try again.",
      ),
    ).toBeInTheDocument();
  });

  it("keeps the entered email and shows a retry message inside the invite dialog", async () => {
    vi.spyOn(tenantAdminApi, "listTenantMembers").mockResolvedValue([]);
    vi.spyOn(tenantAdminApi, "listOwnerInvitations").mockResolvedValue({
      items: [], totalCount: 0, page: 0, size: 100,
    });
    const invite = vi.spyOn(tenantAdminApi, "inviteTenantMember")
      .mockRejectedValueOnce(new ApiProblemError({ status: 401, code: "SESSION_RESTORED_RETRY_ACTION" }))
      .mockResolvedValueOnce(undefined);

    const user = await signInAsOwnerAndOpenMembers();
    await user.click(screen.getByRole("button", { name: "Invite Member" }));
    const dialog = within(screen.getByRole("dialog", { name: "Invite Organization Member" }));
    await user.type(dialog.getByRole("textbox", { name: "Email" }), "teammate@livingdocs.io");
    await user.click(dialog.getByRole("button", { name: "Send Invitation" }));

    expect(await dialog.findByRole("alert")).toHaveTextContent("Your session was restored. Please try your action again.");
    expect(dialog.getByRole("textbox", { name: "Email" })).toHaveValue("teammate@livingdocs.io");
    await user.click(dialog.getByRole("button", { name: "Send Invitation" }));
    expect(await screen.findByText(/Invitation request submitted/i)).toBeInTheDocument();
    expect(invite).toHaveBeenCalledTimes(2);
  });

  it("closes the cancellation dialog and shows the retry message on the page", async () => {
    vi.spyOn(tenantAdminApi, "listTenantMembers").mockResolvedValue([]);
    vi.spyOn(tenantAdminApi, "listOwnerInvitations").mockResolvedValue({
      page: 0, size: 100, totalCount: 1,
      items: [{
        invitationId: "pending", tenantId: TENANT_ID, recipientEmail: "teammate@livingdocs.io",
        status: "PENDING", createdAt: "2026-12-01T00:00:00Z", expiresAt: "2099-12-02T00:00:00Z",
      }],
    });
    vi.spyOn(tenantAdminApi, "cancelTenantInvitation").mockRejectedValue(
      new ApiProblemError({ status: 401, code: "SESSION_RESTORED_RETRY_ACTION" }),
    );

    const user = await signInAsOwnerAndOpenMembers();
    await user.click(await screen.findByRole("button", { name: "Cancel Invite" }));
    await user.click(screen.getByRole("button", { name: "Cancel Invitation" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("Your session was restored. Please try your action again.");
    expect(screen.queryByRole("dialog", { name: "Cancel Pending Invitation" })).not.toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Cancel Invite" })).toBeEnabled();
  });
});
