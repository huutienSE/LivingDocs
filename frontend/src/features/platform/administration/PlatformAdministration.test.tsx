import { fireEvent, render, screen, waitFor, within } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import * as platformApi from "@/api/platformAdministrationApi";
import * as queueApi from "@/api/platformProvisioningApi";
import { ApiProblemError } from "@/api/client/problem";
import { AppProviders } from "@/app/App";
import { AppRoutes } from "@/app/router";
import { clearSession, setAccessToken } from "@/auth/session";

const id = "fdc27c68-42fa-4d3e-9b03-67244ff80156";
const createdAt = "2026-12-11T00:00:00Z";

afterEach(() => {
  document.cookie = "ld_csrf=; Max-Age=0; Path=/";
  clearSession();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

function open(path: string, permissions: string[]) {
  document.cookie = "ld_csrf=test-csrf; Path=/";
  vi.stubGlobal("navigator", { locks: { request: (_name: string, run: () => Promise<unknown>) => run() } });
  setAccessToken("admin-jwt");
  vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue({
    identityId: "actor", tenantId: null, authzRevision: 0, evaluatedAt: createdAt,
    tenantRoles: [], tenantPermissions: [], workspaceGrants: [],
    platformAuthority: { roles: ["PLATFORM_ADMIN"], permissions, authzRevision: 5 },
  });
  render(<AppProviders><MemoryRouter initialEntries={[path]}><AppRoutes /></MemoryRouter></AppProviders>);
}

it("routes an unauthorized deep link to an allowed page without reading the denied resource", async () => {
  const read = vi.spyOn(platformApi, "readPlatformIdentity");
  vi.spyOn(platformApi, "readPlatformOverview").mockResolvedValue({
    activeTenants: 18, suspendedTenants: 1, activeIdentities: 32, inactiveIdentities: 2,
    effectivePlatformAdmins: 1, pendingProvisioningRequests: 3, approvedProvisioningRequests: 4, asOf: createdAt,
  });
  open(`/platform/accounts/${id}`, ["PLATFORM_OVERVIEW_READ"]);
  expect(await screen.findByRole("heading", { name: "Overview" })).toBeInTheDocument();
  await screen.findByText("18");
  const navigation = screen.getByRole("navigation", { name: "Platform navigation" });
  expect(within(navigation).getByRole("link", { name: "Overview" })).toHaveAttribute("aria-current", "page");
  expect(within(navigation).queryByRole("link", { name: "Accounts" })).not.toBeInTheDocument();
  expect(read).not.toHaveBeenCalled();
});

it("keeps Provisioning Requests as the first allowed landing and loads its existing queue", async () => {
  const queue = vi.spyOn(queueApi, "listPlatformProvisioningRequests")
    .mockResolvedValue({ items: [], page: 0, size: 20, totalElements: 0 });
  open("/platform", ["PLATFORM_OVERVIEW_READ", "PLATFORM_PROVISIONING_REQUEST_READ"]);
  expect(await screen.findByRole("heading", { name: "Organization requests" })).toBeInTheDocument();
  await waitFor(() => expect(queue).toHaveBeenCalledWith("PENDING", 0, expect.any(AbortSignal)));
  expect(screen.getByRole("link", { name: "Provisioning Requests" })).toHaveAttribute("aria-current", "page");
});

it("requires another confirmation with the refreshed organization revision after a stale write", async () => {
  const summary = { tenantId: id, name: "Blue Oak", status: "ACTIVE", createdAt } as const;
  vi.spyOn(platformApi, "listPlatformTenants").mockResolvedValue({ items: [summary], nextCursor: null });
  const detail = { ...summary, activeMemberCount: 2, eligibleOwnerCount: 1 };
  vi.spyOn(platformApi, "readPlatformTenant")
    .mockResolvedValueOnce({ ...detail, authzRevision: 4 })
    .mockResolvedValue({ ...detail, authzRevision: 5 });
  const write = vi.spyOn(platformApi, "setPlatformTenantStatus")
    .mockRejectedValueOnce(new ApiProblemError({ status: 409, code: "STALE_VERSION" }))
    .mockResolvedValue({ data: undefined, code: "OK", message: "OK", etag: null, status: 200 });
  open(`/platform/organizations/${id}`, ["PLATFORM_TENANT_READ", "PLATFORM_TENANT_LIFECYCLE_MANAGE"]);
  fireEvent.click(await screen.findByRole("button", { name: "Suspend organization" }));
  fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "  Approved suspension  " } });
  fireEvent.click(screen.getByRole("button", { name: "Confirm change" }));
  await screen.findByText("This record changed. Review the latest details and confirm again.");
  expect(write).toHaveBeenCalledExactlyOnceWith(id, "SUSPENDED", 4, "Approved suspension");
  fireEvent.click(await screen.findByRole("button", { name: "Suspend organization" }));
  fireEvent.change(screen.getByLabelText("Reason"), { target: { value: "Reviewed new revision" } });
  fireEvent.click(screen.getByRole("button", { name: "Confirm change" }));
  await screen.findByText("Change saved.");
  expect(write).toHaveBeenLastCalledWith(id, "SUSPENDED", 5, "Reviewed new revision");
});

it("uses the filtered cursor and resets it when the account filters change", async () => {
  const account = { identityId: id, emailMasked: "c***@example.test", status: "ACTIVE", createdAt } as const;
  const list = vi.spyOn(platformApi, "listPlatformIdentities")
    .mockImplementation(async (filters, cursor) => ({ items: filters.email || cursor ? [] : [account],
      nextCursor: filters.email || cursor ? null : "opaque-account-cursor" }));
  open("/platform/platform-administrators", ["PLATFORM_IDENTITY_READ", "PLATFORM_ADMIN_MANAGE"]);
  await screen.findByRole("link", { name: account.emailMasked });
  fireEvent.click(screen.getByRole("button", { name: "Load more" }));
  await waitFor(() => expect(list).toHaveBeenCalledWith({}, "opaque-account-cursor", expect.any(AbortSignal)));
  fireEvent.change(screen.getByLabelText("Exact email"), { target: { value: "casey@example.test" } });
  fireEvent.click(screen.getByRole("button", { name: "Apply filters" }));
  expect(await screen.findByText("No results")).toBeInTheDocument();
  expect(list).toHaveBeenLastCalledWith({ email: "casey@example.test", status: undefined }, undefined, expect.any(AbortSignal));

  fireEvent.click(screen.getByRole("button", { name: "Clear" }));
  await screen.findByRole("link", { name: account.emailMasked });
  expect((screen.getByLabelText("Exact email") as HTMLInputElement).value).toBe("");
  expect(list).toHaveBeenCalledWith({ email: undefined, status: undefined }, undefined, expect.any(AbortSignal));
});
