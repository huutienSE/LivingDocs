import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { ApiProblemError } from "@/api/client/problem";
import { SidebarAccountMenu } from "@/layouts/SidebarAccountMenu";

const signOutMock = vi.fn<() => Promise<void>>();
let mockSigningOut = false;

vi.mock("@/auth/AuthProvider", () => ({
  useAuth: () => ({
    accessContext: {
      identityId: "11111111-1111-4111-8111-111111111111",
      email: "alice.chen@livingdocs.io",
      tenantId: "tenant-1",
      tenantName: "Acme Engineering",
      authzRevision: 1,
      evaluatedAt: "2026-12-11T00:00:00Z",
      tenantRoles: ["TENANT_OWNER"],
      tenantPermissions: [],
      workspaceGrants: [],
    },
    signOut: signOutMock,
    isSigningOut: mockSigningOut,
  }),
}));

describe("SidebarAccountMenu", () => {
  beforeEach(() => {
    signOutMock.mockReset().mockResolvedValue(undefined);
    mockSigningOut = false;
  });

  it("renders user identity, opens floating account menu, and closes on Escape or outside click", async () => {
    const user = userEvent.setup();
    render(
      <MemoryRouter initialEntries={["/admin"]}>
        <div>
          <button type="button">Outside target</button>
          <SidebarAccountMenu />
        </div>
      </MemoryRouter>,
    );

    const trigger = screen.getByRole("button", { name: "Account menu" });
    expect(trigger).toHaveTextContent("Alice Chen");
    expect(trigger).toHaveTextContent("alice.chen@livingdocs.io");
    expect(screen.queryByRole("menu", { name: "Account actions" })).not.toBeInTheDocument();

    await user.click(trigger);
    expect(screen.getByRole("menu", { name: "Account actions" })).toBeInTheDocument();
    expect(screen.getByRole("menuitem", { name: "Profile & Overview" })).toHaveAttribute("href", "/account");
    expect(screen.getByRole("menuitem", { name: "Access & Permissions" })).toHaveAttribute("href", "/account/access");
    expect(screen.getByRole("menuitem", { name: "Security & Sign-in" })).toHaveAttribute("href", "/account/security");
    expect(screen.getByRole("menuitem", { name: "Invitations & Requests" })).toHaveAttribute("href", "/account/requests");
    expect(screen.getByRole("menuitem", { name: "Sign out" })).toBeInTheDocument();

    await user.keyboard("{Escape}");
    expect(screen.queryByRole("menu", { name: "Account actions" })).not.toBeInTheDocument();

    await user.click(trigger);
    expect(screen.getByRole("menu", { name: "Account actions" })).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Outside target" }));
    expect(screen.queryByRole("menu", { name: "Account actions" })).not.toBeInTheDocument();
  });

  it("keeps menu open and displays alert when sign out fails", async () => {
    signOutMock.mockRejectedValueOnce(new ApiProblemError({ status: 503, code: "SESSION_SECURITY_UNAVAILABLE" }));
    const user = userEvent.setup();
    render(
      <MemoryRouter initialEntries={["/admin"]}>
        <SidebarAccountMenu />
      </MemoryRouter>,
    );

    await user.click(screen.getByRole("button", { name: "Account menu" }));
    await user.click(screen.getByRole("menuitem", { name: "Sign out" }));

    expect(await screen.findByRole("alert")).toHaveTextContent("Session service is temporarily unavailable");
    expect(screen.getByRole("menu", { name: "Account actions" })).toBeInTheDocument();
  });
});
