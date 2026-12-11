import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiProblemError } from "@/api/client/problem";
import * as tenantAdminApi from "@/api/tenantAdminApi";
import { AdminSettingsPage } from "@/features/admin/settings/AdminSettingsPage";

const refreshAccessContext = vi.fn().mockResolvedValue(null);

vi.mock("@/auth/AuthProvider", () => ({
  useAuth: () => ({
    accessContext: {
      identityId: "owner-1",
      tenantId: "tenant-1",
      tenantName: "Acme Engineering",
      tenantRoles: ["TENANT_OWNER"],
      tenantPermissions: ["TENANT_ADMIN"],
      workspaceGrants: [],
    },
    refreshAccessContext,
  }),
}));

function renderSettings() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <AdminSettingsPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("AdminSettingsPage", () => {
  afterEach(() => vi.restoreAllMocks());

  it("updates organization displayName when endpoint is active", async () => {
    vi.spyOn(tenantAdminApi, "fetchTenantDetails").mockResolvedValue({
      tenantId: "tenant-1",
      displayName: "Acme Engineering",
      status: "ACTIVE",
    });
    const updateSpy = vi.spyOn(tenantAdminApi, "updateTenantDetails").mockResolvedValue({
      tenantId: "tenant-1",
      displayName: "Acme Platform Org",
      status: "ACTIVE",
    });

    const user = userEvent.setup();
    renderSettings();

    const input = await screen.findByLabelText("Organization display name");
    const saveBtn = screen.getByRole("button", { name: "Save organization settings" });
    await waitFor(() => expect(saveBtn).toBeEnabled());
    await user.clear(input);
    await user.type(input, "Acme Platform Org");
    await user.click(saveBtn);

    expect(updateSpy).toHaveBeenCalledWith("tenant-1", "Acme Platform Org");
    expect(await screen.findByText("Organization settings updated.")).toBeInTheDocument();
  });

  it("falls back calmly to read-only mode on 404 or 501", async () => {
    vi.spyOn(tenantAdminApi, "fetchTenantDetails").mockRejectedValue(
      new ApiProblemError({ status: 404, code: "NOT_FOUND" }),
    );

    renderSettings();

    expect(
      await screen.findByText(/Organization settings updates are not enabled in this environment yet/i),
    ).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Save organization settings" })).toBeDisabled();
  });
});
