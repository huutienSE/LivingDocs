import { act, fireEvent, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import * as platformApi from "@/api/platformProvisioningApi";
import * as repositoryGrantApi from "@/api/repositoryGrantApi";
import type { AccessContext } from "@/api/authApi";
import * as tenantAdminApi from "@/api/tenantAdminApi";
import * as tenantProvisioningApi from "@/api/tenantProvisioningApi";
import * as workspaceAdminApi from "@/api/workspaceAdminApi";
import { ApiProblemError } from "@/api/client/problem";
import { AppProviders } from "@/app/App";
import { AppRoutes } from "@/app/router";
import { clearSession, getAccessToken } from "@/auth/session";

function renderApp(initialEntry = "/login") {
  return render(
    <AppProviders>
      <MemoryRouter initialEntries={[initialEntry]}>
        <AppRoutes />
      </MemoryRouter>
    </AppProviders>,
  );
}

async function submitLoginForm(email = "user@livingdocs.io", password = "ValidPassword-1234") {
  const user = userEvent.setup();
  await user.type(screen.getByLabelText("Email"), email);
  await user.type(screen.getByLabelText("Password"), password);
  await user.click(screen.getByRole("button", { name: "Sign in" }));
  return user;
}

describe("3-Shell routing from AccessContext", () => {
  beforeEach(() => {
    vi.spyOn(tenantProvisioningApi, "listOwnTenantProvisioningRequests")
      .mockResolvedValue({ items: [], page: 0, size: 20, totalElements: 0 });
  });
  afterEach(() => {
    vi.useRealTimers();
    document.cookie = "ld_csrf=; Max-Age=0; Path=/";
    clearSession();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("lands a Platform-only Identity on the Platform queue", async () => {
    vi.spyOn(authApi, "loginWithPassword").mockResolvedValue({
      accessToken: "jwt-platform", tokenType: "Bearer", expiresIn: 900,
    });
    vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue({
      identityId: "platform", tenantId: null, authzRevision: 0, evaluatedAt: "2026-12-10T00:00:00Z",
      tenantRoles: [], tenantPermissions: [], workspaceGrants: [],
      platformAuthority: { roles: ["PLATFORM_ADMIN"], permissions: ["PLATFORM_PROVISIONING_REQUEST_READ"], authzRevision: 2 },
    });
    vi.spyOn(platformApi, "listPlatformProvisioningRequests")
      .mockResolvedValue({ items: [], page: 0, size: 20, totalElements: 0 });
    renderApp();
    await submitLoginForm();
    expect(await screen.findByRole("heading", { name: "Organization requests" })).toBeInTheDocument();
    expect(screen.getByText("Platform Admin")).toBeInTheDocument();
  });

  it("preserves the Tenant Owner landing for mixed authority and exposes the Platform entry", async () => {
    vi.spyOn(authApi, "loginWithPassword").mockResolvedValue({
      accessToken: "jwt-mixed", tokenType: "Bearer", expiresIn: 900,
    });
    vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue({
      identityId: "mixed", tenantId: "tenant", authzRevision: 1, evaluatedAt: "2026-12-10T00:00:00Z",
      tenantRoles: ["TENANT_OWNER"], tenantPermissions: ["TENANT_ADMIN"], workspaceGrants: [],
      platformAuthority: { roles: ["PLATFORM_ADMIN"], permissions: ["PLATFORM_PROVISIONING_REQUEST_READ"], authzRevision: 2 },
    });
    vi.spyOn(workspaceAdminApi, "listWorkspaces")
      .mockResolvedValue({ items: [], page: 0, size: 100, totalElements: 0 });
    vi.spyOn(repositoryGrantApi, "listOwnerRepositoryGrants")
      .mockResolvedValue({ items: [], page: 0, size: 20, totalCount: 0 });
    renderApp();
    await submitLoginForm();
    expect(await screen.findByRole("link", { name: "Platform Admin" }))
      .toHaveAttribute("href", "/platform/provisioning-requests");
    expect(screen.getByRole("navigation", { name: "Organization navigation" })).toBeInTheDocument();
  });

  it("enables Try again when Retry-After elapses", async () => {
    vi.useFakeTimers();
    document.cookie = "ld_csrf=test-csrf; Path=/";
    vi.stubGlobal("navigator", {
      locks: { request: (_name: string, run: () => Promise<unknown>) => run() },
    });
    const refresh = vi.spyOn(authApi, "refreshBrowserSession")
      .mockRejectedValueOnce(new ApiProblemError({
        status: 429, code: "SESSION_RATE_LIMITED", retryAfterSeconds: 45,
      }))
      .mockRejectedValueOnce(new ApiProblemError({ status: 401, code: "SESSION_INVALID" }));

    await act(async () => { renderApp("/login"); });
    const retry = screen.getByRole("button", { name: "Try again" });
    expect(retry).toBeDisabled();
    expect(screen.getByRole("alert")).toHaveTextContent("Please wait up to 45 seconds");
    await act(async () => { await vi.advanceTimersByTimeAsync(44_999); });
    expect(retry).toBeDisabled();
    expect(refresh).toHaveBeenCalledTimes(1);
    await act(async () => { await vi.advanceTimersByTimeAsync(1); });
    expect(retry).toBeEnabled();
    await act(async () => { fireEvent.click(retry); });
    expect(refresh).toHaveBeenCalledTimes(2);
    expect(screen.getByRole("heading", { name: "Sign in to LivingDocs" })).toBeInTheDocument();
  });

  it.each([
    ["/login", 429, "SESSION_RATE_LIMITED", 45],
    ["/admin", 503, "SESSION_SECURITY_UNAVAILABLE", undefined],
  ])("can sign in from %s after a failed restore", async (path, status, code, retryAfterSeconds) => {
    document.cookie = "ld_csrf=test-csrf; Path=/";
    vi.stubGlobal("navigator", {
      locks: { request: (_name: string, run: () => Promise<unknown>) => run() },
    });
    const refresh = vi.spyOn(authApi, "refreshBrowserSession").mockRejectedValue(
      new ApiProblemError({ status, code, retryAfterSeconds }),
    );

    renderApp(path);
    expect(await screen.findByText("Could not restore your session")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Sign in" }));
    expect(await screen.findByRole("heading", { name: "Sign in to LivingDocs" })).toBeInTheDocument();
    expect(getAccessToken()).toBeNull();
    expect(refresh).toHaveBeenCalledTimes(1);
  });

  it("holds a public route during browser session restore and offers retry after a transient error", async () => {
    document.cookie = "ld_csrf=test-csrf; Path=/";
    vi.stubGlobal("navigator", {
      locks: { request: (_name: string, run: () => Promise<unknown>) => run() },
    });
    const refresh = vi.spyOn(authApi, "refreshBrowserSession")
      .mockRejectedValueOnce(new ApiProblemError({ status: 503, code: "SESSION_SECURITY_UNAVAILABLE" }))
      .mockResolvedValueOnce("jwt-restored");
    const access = vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue({
      identityId: "11111111-1111-4111-8111-111111111111",
      tenantId: null,
      authzRevision: 0,
      evaluatedAt: "2026-12-05T02:00:00Z",
      tenantRoles: [],
      tenantPermissions: [],
      workspaceGrants: [],
    });
    vi.spyOn(tenantAdminApi, "listOwnInvitations").mockResolvedValue([]);

    renderApp("/login");
    expect(screen.getByRole("status")).toHaveTextContent("Restoring your session");
    expect(screen.queryByRole("heading", { name: "Sign in to LivingDocs" })).not.toBeInTheDocument();
    expect(await screen.findByText("Could not restore your session")).toBeInTheDocument();
    await userEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(await screen.findByRole("heading", { name: "You're not in an organization yet" })).toBeInTheDocument();
    expect(refresh).toHaveBeenCalledTimes(2);
    expect(access).toHaveBeenCalledWith(true);
  });

  it("leaves the protected route loading until a rejected refresh resolves", async () => {
    document.cookie = "ld_csrf=test-csrf; Path=/";
    vi.stubGlobal("navigator", {
      locks: { request: (_name: string, run: () => Promise<unknown>) => run() },
    });
    vi.spyOn(authApi, "refreshBrowserSession").mockRejectedValue(
      new ApiProblemError({ status: 403, code: "SESSION_CSRF_INVALID" }),
    );
    renderApp("/admin");
    expect(screen.getByRole("status")).toHaveTextContent("Restoring your session");
    expect(await screen.findByRole("heading", { name: "Sign in to LivingDocs" })).toBeInTheDocument();
  });

  it("handles LOGGED_OUT from another tab while a restore is in flight", async () => {
    document.cookie = "ld_csrf=test-csrf; Path=/";
    vi.stubGlobal("navigator", {
      locks: { request: (_name: string, run: () => Promise<unknown>) => run() },
    });
    let finishRefresh!: (token: string) => void;
    const pendingRefresh = new Promise<string>((resolve) => { finishRefresh = resolve; });
    const refresh = vi.spyOn(authApi, "refreshBrowserSession").mockReturnValue(pendingRefresh);
    const access = vi.spyOn(authApi, "fetchAccessContext");
    const peer = new BroadcastChannel("livingdocs-session");

    try {
      renderApp("/admin");
      expect(refresh).toHaveBeenCalledOnce();
      expect(screen.getByRole("status")).toHaveTextContent("Restoring your session");

      peer.postMessage("LOGGED_OUT");
      expect(await screen.findByRole("heading", { name: "Sign in to LivingDocs" })).toBeInTheDocument();
      await act(async () => { finishRefresh("jwt-from-old-session"); });

      expect(getAccessToken()).toBeNull();
      expect(access).not.toHaveBeenCalled();
      expect(screen.getByRole("heading", { name: "Sign in to LivingDocs" })).toBeInTheDocument();
    } finally {
      peer.close();
    }
  });

  it("redirects unauthenticated access to /admin back to /login", () => {
    renderApp("/admin");
    expect(screen.getByRole("heading", { name: "Sign in to LivingDocs" })).toBeInTheDocument();
  });

  it("routes an unassigned identity to account requests and waits for successful logout", async () => {
    const context: AccessContext = {
      identityId: "11111111-1111-4111-8111-111111111111",
      tenantId: null,
      authzRevision: 0,
      evaluatedAt: "2026-12-05T02:00:00Z",
      tenantRoles: [],
      tenantPermissions: [],
      workspaceGrants: [],
    };

    vi.spyOn(authApi, "loginWithPassword").mockResolvedValue({
      accessToken: "jwt-unassigned",
      tokenType: "Bearer",
      expiresIn: 900,
    });
    vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(context);
    vi.spyOn(workspaceAdminApi, "listWorkspaces").mockResolvedValue({
      items: [],
      page: 0,
      size: 100,
      totalElements: 0,
    });
    vi.spyOn(tenantAdminApi, "listOwnInvitations").mockResolvedValue([]);

    renderApp("/login");
    const user = await submitLoginForm();

    expect(
      await screen.findByRole("heading", { name: "You're not in an organization yet" }),
    ).toBeInTheDocument();
    expect(screen.getByRole("navigation", { name: "Account navigation" })).toBeInTheDocument();
    expect(screen.getByText("11111111-1111-4111-8111-111111111111")).toBeInTheDocument();
    document.cookie = "ld_csrf=test-csrf; Path=/";
    const logout = vi.spyOn(authApi, "logoutBrowserSession")
      .mockRejectedValueOnce(new ApiProblemError({ status: 503, code: "SESSION_SECURITY_UNAVAILABLE" }))
      .mockResolvedValueOnce(undefined);
    const broadcast = vi.spyOn(BroadcastChannel.prototype, "postMessage");

    await user.click(screen.getByRole("button", { name: "Account menu" }));
    await user.click(screen.getByRole("menuitem", { name: "Sign out" }));
    expect(await screen.findByRole("alert")).toHaveTextContent("Session service is temporarily unavailable");
    expect(getAccessToken()).toBe("jwt-unassigned");
    expect(broadcast).not.toHaveBeenCalled();
    await user.click(screen.getByRole("menuitem", { name: "Sign out" }));
    expect(await screen.findByRole("heading", { name: "Sign in to LivingDocs" })).toBeInTheDocument();
    expect(getAccessToken()).toBeNull();
    expect(logout).toHaveBeenCalledTimes(2);
    expect(broadcast.mock.calls).toEqual([["LOGGED_OUT"]]);
  });

  it("redirects legacy /onboarding path to /account/requests", async () => {
    document.cookie = "ld_csrf=test-csrf; Path=/";
    vi.stubGlobal("navigator", { locks: { request: (_name: string, run: () => Promise<unknown>) => run() } });
    vi.spyOn(authApi, "refreshBrowserSession").mockResolvedValue("jwt-unassigned");
    vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue({
      identityId: "11111111-1111-4111-8111-111111111111",
      tenantId: null,
      authzRevision: 0,
      evaluatedAt: "2026-12-05T02:00:00Z",
      tenantRoles: [],
      tenantPermissions: [],
      workspaceGrants: [],
    });
    vi.spyOn(tenantAdminApi, "listOwnInvitations").mockResolvedValue([]);

    renderApp("/onboarding");

    expect(await screen.findByRole("navigation", { name: "Account navigation" })).toBeInTheDocument();
    expect(screen.getByRole("heading", { name: "Invitations & Requests" })).toBeInTheDocument();
  });

  it("routes TENANT_OWNER with workspace grant to Admin and supports switching to Workspace", async () => {
    const context: AccessContext = {
      identityId: "5c94a297-169d-4fea-8582-a22f82dd799e",
      email: "owner@livingdocs.io",
      tenantId: "22222222-2222-4222-8222-222222222222",
      tenantName: "LivingDocs Engineering",
      authzRevision: 8,
      evaluatedAt: "2026-12-05T02:00:00Z",
      tenantRoles: ["TENANT_OWNER"],
      tenantPermissions: ["TENANT_ADMIN"],
      workspaceGrants: [
        {
          workspaceId: "33333333-3333-4333-8333-333333333333",
          workspaceName: "Documentation Platform",
          roles: ["DEVELOPER", "TECHNICAL_LEAD"],
          permissions: ["WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_AUTHOR"],
          repositoryIds: [],
          repositoryGrantStatuses: [
            {
              grantId: "gr-1",
              repositoryConnectionId: "rc-frontend",
              status: "ACTIVE",
              verificationStatus: "VERIFIED",
              effective: true,
              effectiveReason: null,
            },
          ],
        },
      ],
    };

    vi.spyOn(authApi, "loginWithPassword").mockResolvedValue({
      accessToken: "jwt-owner",
      tokenType: "Bearer",
      expiresIn: 900,
    });
    vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(context);
    vi.spyOn(workspaceAdminApi, "listWorkspaces").mockResolvedValue({
      items: [],
      page: 0,
      size: 100,
      totalElements: 0,
    });
    vi.spyOn(repositoryGrantApi, "listOwnerRepositoryGrants").mockResolvedValue({ items: [], totalCount: 0, page: 0, size: 100 });
    vi.spyOn(tenantAdminApi, "listOwnInvitations").mockResolvedValue([]);

    renderApp("/login");
    const user = await submitLoginForm("owner@livingdocs.io");

    expect(await screen.findByRole("heading", { name: "Organization Overview" })).toBeInTheDocument();
    expect(screen.getAllByText("owner@livingdocs.io").length).toBeGreaterThanOrEqual(1);
    expect(screen.getAllByText("LivingDocs Engineering")).toHaveLength(2);
    await user.click(screen.getByRole("button", { name: /Open Workspace/ }));

    expect(await screen.findByRole("heading", { name: "Workspace Overview" })).toBeInTheDocument();
    expect(screen.getByRole("option", { name: "Documentation Platform" })).toBeInTheDocument();
    expect(screen.getByText("rc-frontend")).toBeInTheDocument();
    expect(screen.getByText("Ready for authoring and review")).toBeInTheDocument();

    await user.click(screen.getByRole("button", { name: "Account menu" }));
    await user.click(screen.getByRole("menuitem", { name: "Sign out" }));
    expect(getAccessToken()).toBeNull();
    expect(await screen.findByRole("heading", { name: "Sign in to LivingDocs" })).toBeInTheDocument();
  });

  it("routes workspace-only member directly to WorkspaceShell without Admin button", async () => {
    const context: AccessContext = {
      identityId: "id-dev",
      tenantId: "22222222-2222-4222-8222-222222222222",
      authzRevision: 4,
      evaluatedAt: "2026-12-05T02:00:00Z",
      tenantRoles: [],
      tenantPermissions: [],
      workspaceGrants: [
        {
          workspaceId: "44444444-4444-4444-8444-444444444444",
          roles: ["DEVELOPER"],
          permissions: ["WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_AUTHOR"],
          repositoryIds: [],
          repositoryGrantStatuses: [],
        },
      ],
    };

    vi.spyOn(authApi, "loginWithPassword").mockResolvedValue({
      accessToken: "jwt-dev",
      tokenType: "Bearer",
      expiresIn: 900,
    });
    vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(context);
    vi.spyOn(workspaceAdminApi, "listWorkspaces").mockResolvedValue({
      items: [],
      page: 0,
      size: 100,
      totalElements: 0,
    });
    vi.spyOn(tenantAdminApi, "listOwnInvitations").mockResolvedValue([]);

    renderApp("/login");
    await submitLoginForm("dev@livingdocs.io");

    expect(await screen.findByRole("heading", { name: "Workspace Overview" })).toBeInTheDocument();
    expect(screen.getByText("No repositories linked yet")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Admin Console" })).not.toBeInTheDocument();
  });
});
