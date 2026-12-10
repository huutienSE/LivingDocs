import { render, screen } from "@testing-library/react";
import { describe, expect, it, vi } from "vitest";
import type { PlatformProvisioningItem } from "@/api/platformProvisioningApi";
import { ProvisioningRequestDetailPanel } from "./ProvisioningRequestDetailPanel";

const item: PlatformProvisioningItem = {
  requestId: "e4287c19-19bf-45ce-927a-900000000001",
  requesterIdentityId: "a18c4e20-28ad-46b4-8fd9-100000000001",
  organizationName: "Engineering", purpose: null, status: "APPROVED", version: 1,
  createdAt: "2026-12-10T00:00:00Z",
};
describe("ProvisioningRequestDetailPanel", () => {
  it.each(["APPROVED", "REJECTED", "PROVISIONED", "UNRECOGNIZED"])("does not expose write actions for %s", status => {
    render(<ProvisioningRequestDetailPanel item={{ ...item, status: status as PlatformProvisioningItem["status"] }}
      canDecide onLockChange={vi.fn()} onReload={vi.fn()} onPermissionDenied={vi.fn()} onSuccess={vi.fn()} />);
    expect(screen.getByText("No purpose provided.")).toBeInTheDocument();
    expect(screen.getByText(item.requestId)).toBeInTheDocument();
    expect(screen.getByRole("button", { name: `Copy ${item.requestId}` })).toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Approve" })).not.toBeInTheDocument();
    expect(screen.queryByRole("link")).not.toBeInTheDocument();
    if (status === "APPROVED") expect(screen.getByText("Organization setup is pending.")).toBeInTheDocument();
    if (status === "UNRECOGNIZED") expect(screen.getByText("Unknown")).toBeInTheDocument();
  });
});
