import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as api from "@/api/platformProvisioningApi";
import { ApiProblemError } from "@/api/client/problem";
import { ProvisioningDecisionForm } from "./ProvisioningDecisionForm";

const item: api.PlatformProvisioningItem = {
  requestId: "request-one", requesterIdentityId: "requester", organizationName: "Engineering",
  purpose: null, createdAt: "2026-12-10T00:00:00Z", status: "PENDING", version: 3,
};
const receipt: api.DecisionView = { requestId: item.requestId, status: "APPROVED", version: 4, decidedAt: item.createdAt };
const reason = "Reviewed organization";
afterEach(() => { vi.restoreAllMocks(); });

function setup(canDecide = true) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } });
  const callbacks = {
    onLockChange: vi.fn(), onReload: vi.fn().mockResolvedValue(true),
    onPermissionDenied: vi.fn().mockResolvedValue(undefined), onSuccess: vi.fn().mockResolvedValue(undefined),
  };
  const view = (current = item, permission = canDecide) => <QueryClientProvider client={client}>
    <ProvisioningDecisionForm item={current} canDecide={permission} {...callbacks} />
  </QueryClientProvider>;
  const rendered = render(view());
  return { ...callbacks, user: userEvent.setup(), rerender: (current: api.PlatformProvisioningItem, permission = canDecide) => rendered.rerender(view(current, permission)) };
}

async function decide(user: ReturnType<typeof userEvent.setup>) {
  await user.type(screen.getByLabelText("Decision reason"), reason);
  await user.click(screen.getByRole("button", { name: "Confirm approval" }));
}

describe("ProvisioningDecisionForm", () => {
  it("validates inline and submits trimmed input with the selected version", async () => {
    const call = vi.spyOn(api, "decidePlatformProvisioningRequest").mockResolvedValue(receipt);
    const c = setup();
    await c.user.click(screen.getByRole("button", { name: "Confirm approval" }));
    expect(await screen.findByText("Enter a reason between 8 and 500 characters.")).toBeInTheDocument();
    expect(call).not.toHaveBeenCalled();
    await c.user.type(screen.getByLabelText("Decision reason"), `  ${reason}  `);
    await c.user.click(screen.getByRole("button", { name: "Confirm approval" }));
    await waitFor(() => expect(c.onSuccess).toHaveBeenCalledWith(receipt));
    expect(call).toHaveBeenCalledWith(item.requestId, "APPROVE", reason, 3, expect.any(String));
  });

  it.each([0, 503])("locks an ambiguous %i result and replays the same intent/key/version", async status => {
    const call = vi.spyOn(api, "decidePlatformProvisioningRequest")
      .mockRejectedValueOnce(new ApiProblemError({ status, code: status ? "PERSISTENCE_ERROR" : "NETWORK_ERROR" }))
      .mockResolvedValue(receipt);
    const c = setup();
    await decide(c.user);
    await screen.findByRole("button", { name: "Retry same decision" });
    expect(screen.getByLabelText("Decision reason")).toHaveValue(reason);
    expect(screen.getByLabelText("Decision reason")).toHaveAttribute("readonly");
    expect(screen.getByRole("button", { name: "Reject" })).toBeDisabled();
    expect(c.onLockChange).toHaveBeenLastCalledWith(true);
    c.rerender({ ...item, version: 4 });
    await c.user.click(screen.getByRole("button", { name: "Retry same decision" }));
    await waitFor(() => expect(c.onSuccess).toHaveBeenCalled());
    expect(call.mock.calls[1]).toEqual(call.mock.calls[0]);
    expect(c.onReload).not.toHaveBeenCalled();
  });

  it("keeps a draft on version conflict and requires review before sending a fresh intent", async () => {
    const call = vi.spyOn(api, "decidePlatformProvisioningRequest")
      .mockRejectedValueOnce(new ApiProblemError({ status: 409, code: "PROVISIONING_REQUEST_VERSION_CONFLICT" }))
      .mockResolvedValue(receipt);
    const c = setup();
    await decide(c.user);
    await screen.findByRole("button", { name: "I have reviewed the latest details" });
    expect(screen.getByRole("button", { name: "Confirm approval" })).toBeDisabled();
    expect(screen.getByLabelText("Decision reason")).toHaveValue(reason);
    c.rerender({ ...item, version: 4 });
    expect(call).toHaveBeenCalledTimes(1);
    await c.user.click(screen.getByRole("button", { name: "I have reviewed the latest details" }));
    await c.user.click(screen.getByRole("button", { name: "Confirm approval" }));
    await waitFor(() => expect(call).toHaveBeenCalledTimes(2));
    expect(call.mock.calls[1][3]).toBe(4);
    expect(call.mock.calls[1][4]).not.toBe(call.mock.calls[0][4]);
  });

  it("does not permit review confirmation until reloading succeeds", async () => {
    vi.spyOn(api, "decidePlatformProvisioningRequest").mockRejectedValue(
      new ApiProblemError({ status: 409, code: "PROVISIONING_REQUEST_VERSION_CONFLICT" }));
    const c = setup();
    c.onReload.mockResolvedValueOnce(false).mockResolvedValue(true);
    await decide(c.user);
    await c.user.click(await screen.findByRole("button", { name: "Reload latest details" }));
    await screen.findByRole("button", { name: "I have reviewed the latest details" });
    expect(screen.getByRole("button", { name: "Confirm approval" })).toBeDisabled();
  });

  it("keeps the reason and offers Reject when requester eligibility blocks approval", async () => {
    const call = vi.spyOn(api, "decidePlatformProvisioningRequest")
      .mockRejectedValueOnce(new ApiProblemError({ status: 409, code: "PROVISIONING_REQUESTER_INELIGIBLE" }))
      .mockResolvedValue({ ...receipt, status: "REJECTED" });
    const c = setup();
    await decide(c.user);
    await waitFor(() => expect(c.onReload).toHaveBeenCalled());
    expect(screen.getByRole("button", { name: "Confirm approval" })).toBeDisabled();
    await c.user.click(screen.getByRole("button", { name: "Reject" }));
    expect(screen.getByLabelText("Decision reason")).toHaveValue(reason);
    await c.user.click(screen.getByRole("button", { name: "Confirm rejection" }));
    await waitFor(() => expect(call).toHaveBeenCalledTimes(2));
    expect(call.mock.calls[1][1]).toBe("REJECT");
    expect(call.mock.calls[1][4]).not.toBe(call.mock.calls[0][4]);
  });

  it.each([[409, "PROVISIONING_REQUEST_ALREADY_DECIDED"], [404, "NOT_FOUND"]])("closes a stale form after %s/%s", async (status, code) => {
    vi.spyOn(api, "decidePlatformProvisioningRequest").mockRejectedValue(new ApiProblemError({ status, code }));
    const c = setup();
    await decide(c.user);
    await waitFor(() => expect(c.onReload).toHaveBeenCalled());
    expect(screen.queryByRole("button", { name: "Confirm approval" })).not.toBeInTheDocument();
  });

  it("blocks blind resubmission after an idempotency conflict", async () => {
    const call = vi.spyOn(api, "decidePlatformProvisioningRequest").mockRejectedValue(
      new ApiProblemError({ status: 409, code: "IDEMPOTENCY_CONFLICT" }));
    const c = setup();
    await decide(c.user);
    await screen.findByRole("button", { name: "Refresh status" });
    expect(screen.getByRole("button", { name: "Confirm approval" })).toBeDisabled();
    await c.user.click(screen.getByRole("button", { name: "Refresh status" }));
    expect(call).toHaveBeenCalledTimes(1);
  });

  it("refreshes authority on 403 and retains only an unsent read-only draft", async () => {
    vi.spyOn(api, "decidePlatformProvisioningRequest").mockRejectedValue(
      new ApiProblemError({ status: 403, code: "PLATFORM_PROVISIONING_PERMISSION_REQUIRED" }));
    const c = setup();
    await decide(c.user);
    await waitFor(() => expect(c.onPermissionDenied).toHaveBeenCalledTimes(1));
    expect(screen.getByLabelText("Unsent reason")).toHaveValue(reason);
    expect(screen.queryByRole("button", { name: "Confirm approval" })).not.toBeInTheDocument();
  });

  it("does not show write actions to a read-only actor", () => {
    const call = vi.spyOn(api, "decidePlatformProvisioningRequest");
    setup(false);
    expect(screen.getByText(/View-only access/)).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Approve" })).not.toBeInTheDocument();
    expect(call).not.toHaveBeenCalled();
  });

  it("prevents double submit while a decision is in flight", async () => {
    let resolve!: (result: api.DecisionView) => void;
    const call = vi.spyOn(api, "decidePlatformProvisioningRequest").mockImplementation(() => new Promise(done => { resolve = done; }));
    const c = setup();
    await decide(c.user);
    const form = screen.getByLabelText("Decision reason").closest("form")!;
    fireEvent.submit(form);
    expect(call).toHaveBeenCalledTimes(1);
    expect(screen.getByRole("button", { name: "Submitting..." })).toBeDisabled();
    resolve(receipt);
    await waitFor(() => expect(c.onSuccess).toHaveBeenCalled());
  });
});
