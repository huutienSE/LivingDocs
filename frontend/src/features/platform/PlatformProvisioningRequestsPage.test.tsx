import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { act, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import * as platformApi from "@/api/platformProvisioningApi";
import { ApiProblemError } from "@/api/client/problem";
import { queryKeys } from "@/api/queryKeys";
import { PlatformProvisioningRequestsPage } from "./PlatformProvisioningRequestsPage";

const { refresh, auth } = vi.hoisted(() => ({
  refresh: vi.fn().mockResolvedValue(null),
  auth: { identityId: "platform-actor", revision: 1, permissions: [] as string[] },
}));
vi.mock("@/auth/AuthProvider", () => ({
  useAuth: () => ({
    accessContext: {
      identityId: auth.identityId,
      platformAuthority: { permissions: auth.permissions, authzRevision: auth.revision },
    },
    refreshAccessContext: refresh,
  }),
}));

const item = {
  requestId: "request-one",
  requesterIdentityId: "requester",
  organizationName: "Engineering",
  purpose: "Docs",
  createdAt: "2026-12-10T00:00:00Z",
  status: "PENDING" as const,
  version: 3,
};
const empty = { items: [], page: 0, size: 20, totalElements: 0 };
const approved: platformApi.PlatformProvisioningItem = { ...item, status: "APPROVED", version: 4 };
const creationReceipt = {
  approvedProvisionRequestId: item.requestId, tenantId: "tenant-one", tenantName: item.organizationName,
  tenantStatus: "ACTIVE" as const, initialOwnerIdentityId: item.requesterIdentityId,
  initialOwnerMembershipId: "membership-one", provisionedAt: item.createdAt,
};

function requestPage(entry: platformApi.PlatformProvisioningItem) {
  return { ...empty, items: [entry], totalElements: 1 };
}

function renderQueue() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = () => <QueryClientProvider client={client}><PlatformProvisioningRequestsPage /></QueryClientProvider>;
  const rendered = render(view());
  return { user: userEvent.setup(), rerender: () => rendered.rerender(view()), client };
}

async function enterDecision(user: ReturnType<typeof userEvent.setup>, action: "Approve" | "Reject") {
  await user.click(await screen.findByRole("button", { name: action }));
  await user.type(screen.getByLabelText("Decision reason"), "Reviewed organization");
  await user.click(screen.getByRole("button", {
    name: action === "Approve" ? "Confirm approval" : "Confirm rejection",
  }));
}

async function openApprovedRequest(user: ReturnType<typeof userEvent.setup>) {
  await user.selectOptions(screen.getByLabelText("Status"), "APPROVED");
  await user.click(await screen.findByRole("button", { name: "View Engineering" }));
}

async function openConfirmation(user: ReturnType<typeof userEvent.setup>) {
  await user.click(await screen.findByRole("button", { name: "Create organization" }));
  return screen.getByRole("button", { name: "Confirm creation" });
}

describe("Platform provisioning queue", () => {
  beforeEach(() => {
    refresh.mockReset().mockResolvedValue(null);
    auth.identityId = "platform-actor";
    auth.revision = 1;
    auth.permissions = ["PLATFORM_PROVISIONING_REQUEST_READ", "PLATFORM_PROVISIONING_REQUEST_DECIDE"];
  });
  afterEach(() => { vi.restoreAllMocks(); });

  it("decides the selected version and reloads the queue", async () => {
    const list = vi.spyOn(platformApi, "listPlatformProvisioningRequests")
      .mockResolvedValueOnce({ ...empty, items: [item], totalElements: 1 }).mockResolvedValue(empty);
    const decide = vi.spyOn(platformApi, "decidePlatformProvisioningRequest").mockResolvedValue({
      requestId: item.requestId, status: "APPROVED", version: 4, decidedAt: item.createdAt,
    });
    const { user, client } = renderQueue();
    const approvedKey = queryKeys.platformProvisioningPage("platform-actor", 1, "APPROVED", 0);
    const otherActorKey = queryKeys.platformProvisioningPage("other-actor", 1, "APPROVED", 0);
    client.setQueryData(approvedKey, empty);
    client.setQueryData(otherActorKey, empty);
    await enterDecision(user, "Approve");
    expect(await screen.findByText("Request approved. Organization setup is pending.")).toBeInTheDocument();
    expect(decide).toHaveBeenCalledWith(item.requestId, "APPROVE", "Reviewed organization", 3, expect.any(String));
    await waitFor(() => expect(list).toHaveBeenCalledTimes(2));
    expect(client.getQueryState(approvedKey)?.isInvalidated).toBe(true);
    expect(client.getQueryState(otherActorKey)?.isInvalidated).toBe(false);
  });

  it("refreshes the stale queue after a conflict", async () => {
    const list = vi.spyOn(platformApi, "listPlatformProvisioningRequests")
      .mockResolvedValueOnce({ ...empty, items: [item], totalElements: 1 }).mockResolvedValue(empty);
    vi.spyOn(platformApi, "decidePlatformProvisioningRequest").mockRejectedValue(
      new ApiProblemError({ status: 409, code: "PROVISIONING_REQUEST_VERSION_CONFLICT" }),
    );
    const { user } = renderQueue();
    await enterDecision(user, "Reject");
    expect(await screen.findByText(/The selected request is no longer in this queue/)).toBeInTheDocument();
    await waitFor(() => expect(list).toHaveBeenCalledTimes(2));
    expect(screen.queryByRole("button", { name: "Confirm rejection" })).not.toBeInTheDocument();
  });

  it("refreshes current authority when a decision is denied", async () => {
    vi.spyOn(platformApi, "listPlatformProvisioningRequests")
      .mockResolvedValue({ ...empty, items: [item], totalElements: 1 });
    vi.spyOn(platformApi, "decidePlatformProvisioningRequest").mockRejectedValue(
      new ApiProblemError({ status: 403, code: "PLATFORM_PROVISIONING_PERMISSION_REQUIRED" }),
    );
    const { user } = renderQueue();
    await enterDecision(user, "Approve");
    await waitFor(() => expect(refresh).toHaveBeenCalledTimes(1));
  });

  it("keeps read-only access after refresh and filter changes", async () => {
    auth.permissions = ["PLATFORM_PROVISIONING_REQUEST_READ"];
    vi.spyOn(platformApi, "listPlatformProvisioningRequests").mockResolvedValue({ ...empty, items: [item], totalElements: 1 });
    const decide = vi.spyOn(platformApi, "decidePlatformProvisioningRequest");
    const { user } = renderQueue();
    await screen.findByText(/View-only access/);
    await user.click(screen.getByRole("button", { name: "Refresh" }));
    await user.selectOptions(screen.getByLabelText("Status"), "APPROVED");
    await user.selectOptions(screen.getByLabelText("Status"), "PENDING");
    await user.click(await screen.findByRole("button", { name: "View Engineering" }));
    expect(await screen.findByText(/View-only access/)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Approve" })).not.toBeInTheDocument();
    expect(decide).not.toHaveBeenCalled();
  });

  it("keeps the draft visible and disables decisions if a conflict reload fails", async () => {
    vi.spyOn(platformApi, "listPlatformProvisioningRequests")
      .mockResolvedValueOnce({ ...empty, items: [item], totalElements: 1 })
      .mockRejectedValue(new ApiProblemError({ status: 0, code: "NETWORK_ERROR" }));
    const decide = vi.spyOn(platformApi, "decidePlatformProvisioningRequest").mockRejectedValue(
      new ApiProblemError({ status: 409, code: "PROVISIONING_REQUEST_VERSION_CONFLICT" }));
    const { user } = renderQueue();
    await enterDecision(user, "Approve");
    await screen.findByText(/Previously loaded requests/);
    expect(screen.getByLabelText("Decision reason")).toHaveValue("Reviewed organization");
    expect(screen.getByRole("button", { name: "Confirm approval" })).toBeDisabled();
    expect(decide).toHaveBeenCalledTimes(1);
  });

  it("cancels a superseded filter request and does not show its stale results", async () => {
    let complete!: (value: Awaited<ReturnType<typeof platformApi.listPlatformProvisioningRequests>>) => void;
    let firstSignal: AbortSignal | undefined;
    vi.spyOn(platformApi, "listPlatformProvisioningRequests")
      .mockImplementationOnce((_status, _page, signal) => {
        firstSignal = signal;
        return new Promise(resolve => { complete = resolve; });
      }).mockResolvedValue(empty);
    const { user } = renderQueue();
    await user.selectOptions(screen.getByLabelText("Status"), "APPROVED");
    await screen.findByText("No approved requests");
    expect(firstSignal?.aborted).toBe(true);
    await act(async () => { complete({ ...empty, items: [item], totalElements: 1 }); });
    expect(screen.queryByRole("button", { name: "View Engineering" })).not.toBeInTheDocument();
  });

  it("returns to a valid page after the last request on the last page is decided", async () => {
    let decided = false;
    const list = vi.spyOn(platformApi, "listPlatformProvisioningRequests").mockImplementation(async (_status, page) => ({
      ...empty, page, totalElements: decided ? 20 : 21,
      items: page === 0 ? [{ ...item, requestId: "first-page" }] : decided ? [] : [item],
    }));
    vi.spyOn(platformApi, "decidePlatformProvisioningRequest").mockImplementation(async () => {
      decided = true;
      return { requestId: item.requestId, status: "REJECTED", version: 4, decidedAt: item.createdAt };
    });
    const { user } = renderQueue();
    await user.click(await screen.findByRole("button", { name: "Next" }));
    await screen.findByText("Page 2 of 2");
    await user.click(screen.getByRole("button", { name: "View Engineering" }));
    await enterDecision(user, "Reject");
    await screen.findByText("Page 1 of 1");
    expect(screen.getByRole("button", { name: "Previous" })).toBeDisabled();
    expect(list.mock.calls.filter(([, page]) => page === 0).length).toBeGreaterThanOrEqual(2);
  });

  it("locks filter, pagination and selection while sending or awaiting an uncertain retry", async () => {
    let fail!: (error: Error) => void;
    vi.spyOn(platformApi, "listPlatformProvisioningRequests").mockResolvedValue({ ...empty, items: [item], totalElements: 21 });
    vi.spyOn(platformApi, "decidePlatformProvisioningRequest").mockImplementation(() => new Promise((_done, reject) => { fail = reject; }));
    const { user } = renderQueue();
    await enterDecision(user, "Approve");
    await screen.findByRole("button", { name: "Submitting..." });
    expect(screen.getByLabelText("Status")).toBeDisabled();
    expect(screen.getByRole("button", { name: "Next" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "View Engineering" })).toBeDisabled();
    await act(async () => { fail(new Error("Connection interrupted")); });
    await screen.findByRole("button", { name: "Retry same decision" });
    expect(screen.getByLabelText("Status")).toBeDisabled();
    expect(screen.getByRole("button", { name: "Refresh" })).toBeDisabled();
  });

  it("refreshes authority once on queue 403 without repeatedly fetching", async () => {
    const list = vi.spyOn(platformApi, "listPlatformProvisioningRequests").mockRejectedValue(
      new ApiProblemError({ status: 403, code: "PLATFORM_PROVISIONING_PERMISSION_REQUIRED" }));
    renderQueue();
    await screen.findByText("Requests could not be loaded");
    expect(refresh).toHaveBeenCalledTimes(1);
    expect(list).toHaveBeenCalledTimes(1);
    expect(screen.queryByRole("button", { name: "Approve" })).not.toBeInTheDocument();
  });

  it("removes resource data and actions when read permission is revoked", async () => {
    vi.spyOn(platformApi, "listPlatformProvisioningRequests").mockResolvedValue({ ...empty, items: [item], totalElements: 1 });
    const { rerender } = renderQueue();
    await screen.findByRole("button", { name: "View Engineering" });
    auth.permissions = [];
    auth.revision++;
    rerender();
    await screen.findByText("Queue access is no longer available");
    expect(screen.queryByRole("button", { name: "View Engineering" })).not.toBeInTheDocument();
    expect(screen.queryByLabelText("Decision reason")).not.toBeInTheDocument();
  });

  describe("organization creation", () => {
    beforeEach(() => {
      auth.permissions = ["PLATFORM_PROVISIONING_REQUEST_READ", "PLATFORM_TENANT_PROVISION", "PLATFORM_INITIAL_OWNER_ASSIGN"];
      vi.spyOn(platformApi, "listPlatformProvisioningRequests").mockImplementation(async status =>
        status === "APPROVED" ? requestPage(approved) : empty,
      );
    });

    it.each(["PLATFORM_TENANT_PROVISION", "PLATFORM_INITIAL_OWNER_ASSIGN"])("hides creation when %s is missing", async missing => {
      auth.permissions = auth.permissions.filter(permission => permission !== missing);
      const { user } = renderQueue();
      await openApprovedRequest(user);
      expect(screen.getByText("Organization setup is pending.")).toBeInTheDocument();
      expect(screen.queryByRole("button", { name: "Create organization" })).not.toBeInTheDocument();
    });

    it("cancels without a POST, then confirms once and moves the request to Provisioned", async () => {
      let finish!: (value: typeof creationReceipt) => void;
      const provision = vi.spyOn(platformApi, "provisionPlatformTenant")
        .mockImplementation(() => new Promise(resolve => { finish = resolve; }));
      vi.mocked(platformApi.listPlatformProvisioningRequests).mockImplementation(async status => {
        if (status === "APPROVED") return requestPage(approved);
        if (status === "PROVISIONED") return requestPage({ ...approved, status: "PROVISIONED" });
        return empty;
      });
      const { user, client } = renderQueue();
      const otherActor = queryKeys.platformProvisioningPage("another-admin", 1, "APPROVED", 0);
      client.setQueryData(otherActor, empty);
      await openApprovedRequest(user);
      await openConfirmation(user);
      expect(screen.getByRole("heading", { name: "Confirm organization creation" })).toHaveFocus();
      expect(screen.getByText(/make the requester its initial owner/)).toBeInTheDocument();
      await user.click(screen.getByRole("button", { name: "Cancel" }));
      expect(screen.getByRole("button", { name: "Create organization" })).toHaveFocus();
      expect(provision).not.toHaveBeenCalled();

      await user.dblClick(await openConfirmation(user));
      expect(provision).toHaveBeenCalledExactlyOnceWith(item.requestId, approved.version, expect.any(String));
      expect(screen.getByLabelText("Status")).toBeDisabled();
      await act(async () => { finish(creationReceipt); });
      expect(await screen.findByText("Organization “Engineering” was created.")).toBeInTheDocument();
      expect(screen.getByLabelText("Status")).toHaveValue("PROVISIONED");
      await user.click(await screen.findByRole("button", { name: "View Engineering" }));
      expect(screen.queryByRole("button", { name: "Create organization" })).not.toBeInTheDocument();
      expect(client.getQueryState(otherActor)?.isInvalidated).toBe(false);
    });

    it.each([0, 503])("replays the exact request, version and key after an ambiguous HTTP %i outcome", async status => {
      const provision = vi.spyOn(platformApi, "provisionPlatformTenant")
        .mockRejectedValueOnce(new ApiProblemError({ status, code: "NETWORK_ERROR" }))
        .mockResolvedValueOnce(creationReceipt);
      const { user } = renderQueue();
      await openApprovedRequest(user);
      await user.click(await openConfirmation(user));
      await screen.findByRole("button", { name: "Retry creation" });
      expect(screen.getByLabelText("Status")).toBeDisabled();
      vi.mocked(platformApi.listPlatformProvisioningRequests).mockResolvedValue(requestPage({ ...approved, version: 5 }));
      await user.click(screen.getByRole("button", { name: "Check latest status" }));
      await user.click(await screen.findByRole("button", { name: "Retry creation" }));
      await screen.findByText("Organization “Engineering” was created.");
      expect(provision.mock.calls[1]).toEqual(provision.mock.calls[0]);
    });

    it("requires a successful reload and a fresh confirmation after a version conflict", async () => {
      const list = vi.mocked(platformApi.listPlatformProvisioningRequests);
      const provision = vi.spyOn(platformApi, "provisionPlatformTenant")
        .mockImplementationOnce(async () => {
          list.mockRejectedValueOnce(new Error("Connection lost"));
          throw new ApiProblemError({ status: 409, code: "PROVISIONING_REQUEST_VERSION_CONFLICT" });
        })
        .mockResolvedValueOnce(creationReceipt);
      const { user } = renderQueue();
      await openApprovedRequest(user);
      await user.click(await openConfirmation(user));
      const reload = await screen.findByRole("button", { name: "Reload latest details" });
      expect(screen.queryByRole("button", { name: "Confirm creation" })).not.toBeInTheDocument();
      expect(provision).toHaveBeenCalledTimes(1);
      list.mockResolvedValue(requestPage({ ...approved, version: 5 }));
      await user.click(reload);
      await user.click(await openConfirmation(user));
      await screen.findByText("Organization “Engineering” was created.");
      expect(provision.mock.calls[1].slice(0, 2)).toEqual([item.requestId, 5]);
      expect(provision.mock.calls[1][2]).not.toEqual(provision.mock.calls[0][2]);
    });

    it.each([
      ["PROVISIONING_REQUEST_APPROVAL_INVALIDATED", "INVALIDATED", /approval has been invalidated/],
      ["PROVISIONING_REQUEST_ALREADY_PROVISIONED", "PROVISIONED", /already created for this request/],
    ] as const)("reconciles %s as %s", async (code, status, message) => {
      vi.spyOn(platformApi, "provisionPlatformTenant").mockRejectedValue(new ApiProblemError({ status: 409, code }));
      const { user } = renderQueue();
      await openApprovedRequest(user);
      await user.click(await openConfirmation(user));
      expect(await screen.findByText(message)).toBeInTheDocument();
      expect(screen.getByLabelText("Status")).toHaveValue(status);
      expect(screen.queryByRole("button", { name: "Create organization" })).not.toBeInTheDocument();
    });

    it("refreshes access context after provisioning is denied", async () => {
      vi.spyOn(platformApi, "provisionPlatformTenant").mockRejectedValue(new ApiProblemError({
        status: 403, code: "PLATFORM_TENANT_PROVISION_PERMISSION_REQUIRED",
      }));
      const { user } = renderQueue();
      await openApprovedRequest(user);
      await user.click(await openConfirmation(user));
      expect(await screen.findByText(/no longer have permission to create organizations/)).toBeInTheDocument();
      expect(refresh).toHaveBeenCalledTimes(1);
      expect(screen.queryByRole("button", { name: "Create organization" })).not.toBeInTheDocument();
    });

    it.each([
      ["IDEMPOTENCY_CONFLICT", /conflicts with an earlier one/],
      ["PROVISIONING_REQUEST_APPROVAL_UNVERIFIED", /approval could not be verified/],
    ] as const)("blocks resubmission after %s", async (code, message) => {
      vi.spyOn(platformApi, "provisionPlatformTenant").mockRejectedValue(new ApiProblemError({ status: 409, code }));
      const { user } = renderQueue();
      await openApprovedRequest(user);
      await user.click(await openConfirmation(user));
      expect(await screen.findByText(message)).toBeInTheDocument();
      expect(screen.getByLabelText("Status")).toHaveValue("APPROVED");
      expect(screen.queryByRole("button", { name: "Retry creation" })).not.toBeInTheDocument();
      expect(screen.queryByRole("button", { name: "Create organization" })).not.toBeInTheDocument();
    });
  });
});
