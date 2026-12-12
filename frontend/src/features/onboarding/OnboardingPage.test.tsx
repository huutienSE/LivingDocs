import { cleanup, render, screen, within } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import type { AccessContext } from "@/api/authApi";
import { ApiProblemError } from "@/api/client/problem";
import * as repositoryGrantApi from "@/api/repositoryGrantApi";
import * as tenantAdminApi from "@/api/tenantAdminApi";
import * as provisioningApi from "@/api/tenantProvisioningApi";
import type { TenantProvisioningRequest } from "@/api/tenantProvisioningApi";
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

async function signInAsUnassigned(platformAuthority?: AccessContext["platformAuthority"]) {
  const unassignedCtx: AccessContext = {
    identityId: "11111111-1111-4111-8111-111111111111",
    tenantId: null,
    authzRevision: 0,
    evaluatedAt: "2026-12-05T03:00:00Z",
    tenantRoles: [],
    tenantPermissions: [],
    workspaceGrants: [],
    platformAuthority,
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

const emptyRequests = { items: [], page: 0, size: 20, totalElements: 0 };

describe("OnboardingPage", () => {
  beforeEach(() => {
    vi.spyOn(provisioningApi, "listOwnTenantProvisioningRequests").mockResolvedValue(emptyRequests);
  });
  afterEach(() => {
    clearSession();
    document.cookie = "ld_csrf=; Max-Age=0; Path=/";
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("hides the provisioning form for an active Platform Administrator", async () => {
    vi.spyOn(tenantAdminApi, "listOwnInvitations").mockResolvedValue([]);
    await signInAsUnassigned({ roles: ["PLATFORM_ADMIN"], permissions: [], authzRevision: 2 });
    expect(await screen.findByText("No Organization")).toBeInTheDocument();
    expect(screen.queryByLabelText("Organization name")).not.toBeInTheDocument();
  });

  it("updates the organization status when reloading finds an approved request", async () => {
    vi.spyOn(tenantAdminApi, "listOwnInvitations").mockResolvedValue([]);
    const pending: TenantProvisioningRequest = {
      requestId: "engineering-request", organizationName: "Engineering", purpose: null,
      createdAt: "2026-12-10T00:00:00Z", status: "PENDING",
    };
    const list = vi.mocked(provisioningApi.listOwnTenantProvisioningRequests);
    list.mockResolvedValue({ ...emptyRequests, totalElements: 1, items: [pending] });

    const { user } = await signInAsUnassigned();
    expect(await screen.findByText("Pending", { exact: true })).toBeInTheDocument();
    expect(screen.getByText("Waiting for invitation")).toBeInTheDocument();

    list.mockResolvedValue({
      ...emptyRequests, totalElements: 1, items: [{ ...pending, status: "APPROVED" }],
    });
    const nav = screen.getByRole("navigation", { name: "Account navigation" });
    await user.click(within(nav).getByRole("link", { name: /Access & Permissions/ }));
    await screen.findByRole("heading", { name: "Access, Roles & Repository Grants" });
    await user.click(within(nav).getByRole("link", { name: /Invitations & Requests/ }));

    expect(await screen.findByText("Organization setup is pending", { exact: true })).toBeInTheDocument();
    expect(screen.queryByText("Waiting for invitation")).not.toBeInTheDocument();
    expect(screen.getByText("Approved. Organization setup is pending.")).toBeInTheDocument();
    expect(screen.getByText("Approved", { exact: true })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Request an organization" })).not.toBeInTheDocument();
  });

  it("reuses the key on network retry and sends a fresh key after rejection", async () => {
    vi.spyOn(tenantAdminApi, "listOwnInvitations").mockResolvedValue([]);
    const pending: TenantProvisioningRequest = {
      requestId: "first-request", organizationName: "Test Org", purpose: null,
      createdAt: "2026-12-10T00:00:00Z", status: "PENDING",
    };
    const list = vi.mocked(provisioningApi.listOwnTenantProvisioningRequests);
    const submit = vi.spyOn(provisioningApi, "submitTenantProvisioningRequest")
      .mockRejectedValueOnce(new Error("Connection lost"))
      .mockImplementationOnce(async () => {
        list.mockResolvedValue({ ...emptyRequests, items: [pending], totalElements: 1 });
        return pending;
      })
      .mockImplementationOnce(async () => pending);
    const { user } = await signInAsUnassigned();
    await user.type(await screen.findByLabelText("Organization name"), "Test Org");
    await user.click(screen.getByRole("button", { name: "Request an organization" }));
    expect(await screen.findByRole("alert")).toBeInTheDocument();
    await user.click(screen.getByRole("button", { name: "Request an organization" }));
    expect(await screen.findByText("You already have an open request.")).toBeInTheDocument();
    expect(submit.mock.calls[0][1]).toEqual(submit.mock.calls[1][1]);
    list.mockResolvedValue({ ...emptyRequests, items: [{ ...pending, status: "REJECTED" }], totalElements: 1 });
    const nav = screen.getByRole("navigation", { name: "Account navigation" });
    await user.click(within(nav).getByRole("link", { name: /Access & Permissions/ }));
    await screen.findByRole("heading", { name: "Access, Roles & Repository Grants" });
    await user.click(within(nav).getByRole("link", { name: /Invitations & Requests/ }));
    await user.type(await screen.findByLabelText("Organization name"), "Test Org");
    await user.click(screen.getByRole("button", { name: "Request an organization" }));
    expect(submit.mock.calls[2][1]).not.toEqual(submit.mock.calls[1][1]);
  });

  it("uses the existing session to enter Tenant Owner administration after provisioning", async () => {
    vi.spyOn(tenantAdminApi, "listOwnInvitations").mockResolvedValue([]);
    vi.spyOn(workspaceAdminApi, "listWorkspaces").mockResolvedValue({
      items: [],
      page: 0,
      size: 100,
      totalElements: 0,
    });
    vi.spyOn(repositoryGrantApi, "listOwnerRepositoryGrants").mockResolvedValue({
      items: [],
      page: 0,
      size: 100,
      totalCount: 0,
    });
    const { fetchCtxSpy } = await signInAsUnassigned();
    await screen.findByText("Pending Invitations");
    fetchCtxSpy.mockResolvedValue({
      identityId: "11111111-1111-4111-8111-111111111111",
      tenantId: "22222222-2222-4222-8222-222222222222",
      tenantName: "Provisioned organization",
      authzRevision: 4,
      evaluatedAt: "2026-12-10T00:00:00Z",
      tenantRoles: ["TENANT_OWNER"],
      tenantPermissions: ["TENANT_ADMIN"],
      workspaceGrants: [],
    });
    document.cookie = "ld_csrf=test-csrf; Path=/";
    vi.stubGlobal("navigator", { locks: { request: (_name: string, run: () => Promise<unknown>) => run() } });
    vi.spyOn(authApi, "refreshBrowserSession").mockResolvedValue("jwt-user");
    cleanup();
    renderApp("/login");
    expect(await screen.findByRole("navigation", { name: "Organization navigation" })).toBeInTheDocument();
    expect(authApi.loginWithPassword).toHaveBeenCalledTimes(1);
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

  it("submits a request, reuses its key after a network failure, and shows PENDING after readback", async () => {
    vi.spyOn(tenantAdminApi, "listOwnInvitations").mockResolvedValue([]);
    const own = vi.mocked(provisioningApi.listOwnTenantProvisioningRequests);
    const request: TenantProvisioningRequest = {
      requestId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
      organizationName: "Engineering",
      purpose: "Documentation",
      status: "PENDING",
      createdAt: "2026-12-10T00:00:00Z",
    };
    const submit = vi.spyOn(provisioningApi, "submitTenantProvisioningRequest")
      .mockRejectedValueOnce(new ApiProblemError({ status: 0, code: "NETWORK_ERROR", detail: "Connection interrupted" }))
      .mockImplementationOnce(async () => {
        own.mockResolvedValue({ ...emptyRequests, items: [request], totalElements: 1 });
        return request;
      });
    const { user } = await signInAsUnassigned();

    await user.type(await screen.findByLabelText("Organization name"), " Engineering ");
    await user.type(screen.getByLabelText("Purpose (optional)"), " Documentation ");
    await user.click(screen.getByRole("button", { name: "Request an organization" }));
    await screen.findByText("Unable to connect to the server. Please try again.");
    await user.click(screen.getByRole("button", { name: "Request an organization" }));

    expect(await screen.findByText("Engineering")).toBeInTheDocument();
    expect(screen.getByText("Pending", { exact: true })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Request an organization" })).not.toBeInTheDocument();
    expect(submit.mock.calls[0]).toEqual([{ organizationName: "Engineering", purpose: "Documentation" }, expect.any(String)]);
    expect(submit.mock.calls[1]).toEqual(submit.mock.calls[0]);
  });

  it("reloads its list after a concurrent open request conflict", async () => {
    vi.spyOn(tenantAdminApi, "listOwnInvitations").mockResolvedValue([]);
    const own = vi.mocked(provisioningApi.listOwnTenantProvisioningRequests);
    vi.spyOn(provisioningApi, "submitTenantProvisioningRequest").mockImplementation(async () => {
      own.mockResolvedValue({ ...emptyRequests, totalElements: 1, items: [{
        requestId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
        organizationName: "Existing organization",
        purpose: null,
        status: "APPROVED",
        createdAt: "2026-12-10T00:00:00Z",
      }] });
      throw new ApiProblemError({ status: 409, code: "TENANT_PROVISIONING_REQUEST_ALREADY_OPEN" });
    });
    const { user } = await signInAsUnassigned();

    await user.type(await screen.findByLabelText("Organization name"), "Engineering");
    await user.click(screen.getByRole("button", { name: "Request an organization" }));

    expect(await screen.findByText("Existing organization")).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Request an organization" })).not.toBeInTheDocument();
  });

});
