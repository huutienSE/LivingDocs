import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import * as platformApi from "@/api/platformProvisioningApi";
import { ApiProblemError } from "@/api/client/problem";
import { PlatformProvisioningRequestsPage } from "./PlatformProvisioningRequestsPage";

const { refresh } = vi.hoisted(() => ({ refresh: vi.fn().mockResolvedValue(null) }));
vi.mock("@/auth/AuthProvider", () => ({
  useAuth: () => ({
    accessContext: {
      identityId: "platform-actor",
      platformAuthority: { permissions: ["PLATFORM_PROVISIONING_REQUEST_DECIDE"] },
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

function renderQueue() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  render(<QueryClientProvider client={client}><PlatformProvisioningRequestsPage /></QueryClientProvider>);
  return userEvent.setup();
}

async function enterDecision(user: ReturnType<typeof userEvent.setup>, action: "Approve" | "Reject") {
  await user.click(await screen.findByRole("button", { name: action }));
  await user.type(screen.getByLabelText("Decision reason"), "Reviewed organization");
  await user.click(screen.getByRole("button", {
    name: action === "Approve" ? "Confirm approval" : "Confirm rejection",
  }));
}

describe("Platform provisioning queue", () => {
  beforeEach(() => { refresh.mockResolvedValue(null); });
  afterEach(() => { vi.restoreAllMocks(); });

  it("decides the selected version and reloads the queue", async () => {
    const list = vi.spyOn(platformApi, "listPlatformProvisioningRequests")
      .mockResolvedValueOnce({ ...empty, items: [item], totalElements: 1 }).mockResolvedValue(empty);
    const decide = vi.spyOn(platformApi, "decidePlatformProvisioningRequest").mockResolvedValue({
      requestId: item.requestId, status: "APPROVED", version: 4, decidedAt: item.createdAt,
    });
    const user = renderQueue();
    await enterDecision(user, "Approve");
    expect(await screen.findByText("Request approved.")).toBeInTheDocument();
    expect(decide).toHaveBeenCalledWith(item.requestId, "APPROVE", "Reviewed organization", 3, expect.any(String));
    await waitFor(() => expect(list).toHaveBeenCalledTimes(2));
  });

  it("refreshes the stale queue after a conflict", async () => {
    const list = vi.spyOn(platformApi, "listPlatformProvisioningRequests")
      .mockResolvedValueOnce({ ...empty, items: [item], totalElements: 1 }).mockResolvedValue(empty);
    vi.spyOn(platformApi, "decidePlatformProvisioningRequest").mockRejectedValue(
      new ApiProblemError({ status: 409, code: "PROVISIONING_REQUEST_VERSION_CONFLICT" }),
    );
    const user = renderQueue();
    await enterDecision(user, "Reject");
    expect(await screen.findByRole("alert")).toBeInTheDocument();
    await waitFor(() => expect(list).toHaveBeenCalledTimes(2));
    expect(screen.queryByRole("button", { name: "Confirm rejection" })).not.toBeInTheDocument();
  });

  it("refreshes current authority when a decision is denied", async () => {
    vi.spyOn(platformApi, "listPlatformProvisioningRequests")
      .mockResolvedValue({ ...empty, items: [item], totalElements: 1 });
    vi.spyOn(platformApi, "decidePlatformProvisioningRequest").mockRejectedValue(
      new ApiProblemError({ status: 403, code: "PLATFORM_PROVISIONING_PERMISSION_REQUIRED" }),
    );
    const user = renderQueue();
    await enterDecision(user, "Approve");
    await waitFor(() => expect(refresh).toHaveBeenCalledTimes(1));
  });
});
