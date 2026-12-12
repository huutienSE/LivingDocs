import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import { ApiProblemError } from "@/api/client/problem";
import { AccountAccessPage } from "@/features/account/AccountAccessPage";
import { AccountOverviewPage } from "@/features/account/AccountOverviewPage";
import { AccountSecurityPage } from "@/features/account/AccountSecurityPage";

const mockAccessContext: authApi.AccessContext = {
  identityId: "id-alice-1",
  email: "alice@livingdocs.io",
  tenantId: "tenant-1",
  tenantName: "Acme Engineering",
  authzRevision: 4,
  evaluatedAt: "2026-12-11T00:00:00Z",
  tenantRoles: ["TENANT_OWNER"],
  tenantPermissions: ["TENANT_ADMIN"],
  workspaceGrants: [
    {
      workspaceId: "ws-payments",
      workspaceName: "Core Payments",
      roles: ["TECHNICAL_LEAD"],
      permissions: ["WORKSPACE_VIEW", "DOCUMENT_READ", "DRIFT_READ"],
      repositoryIds: ["repo-1"],
      repositoryGrantStatuses: [],
    },
    {
      workspaceId: "ws-billing",
      workspaceName: "Billing Gateway",
      roles: ["DEVELOPER"],
      permissions: ["WORKSPACE_VIEW", "DOCUMENT_AUTHOR"],
      repositoryIds: [],
      repositoryGrantStatuses: [],
    },
  ],
};

vi.mock("@/auth/AuthProvider", () => ({
  useAuth: () => ({
    accessContext: mockAccessContext,
    refreshAccessContext: vi.fn().mockResolvedValue(mockAccessContext),
    isRefreshingContext: false,
    signOut: vi.fn().mockResolvedValue(undefined),
    isSigningOut: false,
  }),
}));

function renderWithClient(ui: React.ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter>{ui}</MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("Identity Hub (/account) pages", () => {
  afterEach(() => vi.restoreAllMocks());

  it("updates displayName via PATCH when profile endpoint is active", async () => {
    vi.spyOn(authApi, "fetchUserProfile").mockResolvedValue({
      identityId: "id-alice-1",
      email: "alice@livingdocs.io",
      displayName: "Alice",
      activeTenantId: "tenant-1",
    });
    const updateSpy = vi.spyOn(authApi, "updateUserProfile").mockResolvedValue({
      identityId: "id-alice-1",
      email: "alice@livingdocs.io",
      displayName: "Alice Chen",
      activeTenantId: "tenant-1",
    });

    const user = userEvent.setup();
    renderWithClient(<AccountOverviewPage />);

    const input = await screen.findByLabelText("Display name");
    await waitFor(() => expect(input).toHaveValue("Alice"));
    await user.clear(input);
    await user.type(input, "Alice Chen");
    await user.click(screen.getByRole("button", { name: "Save profile" }));

    expect(updateSpy).toHaveBeenCalledWith("Alice Chen");
    expect(await screen.findByText("Profile updated.")).toBeInTheDocument();
  });

  it("degrades calmly to read-only notice on 501 for profile endpoint", async () => {
    vi.spyOn(authApi, "fetchUserProfile").mockRejectedValue(
      new ApiProblemError({ status: 501, code: "NOT_IMPLEMENTED" }),
    );

    renderWithClient(<AccountOverviewPage />);

    expect(
      await screen.findByText(/Profile editing is not enabled in this environment yet/i),
    ).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "Save profile" })).toBeDisabled();
  });

  it("filters workspace roles and permissions live on AccountAccessPage", async () => {
    const user = userEvent.setup();
    renderWithClient(<AccountAccessPage />);

    expect(screen.getByText("Core Payments")).toBeInTheDocument();
    expect(screen.getByText("Billing Gateway")).toBeInTheDocument();

    await user.type(screen.getByLabelText(/Filter workspaces or permissions/i), "Billing");
    expect(screen.getByText("Billing Gateway")).toBeInTheDocument();
    expect(screen.queryByText("Core Payments")).not.toBeInTheDocument();
  });

  it("unlocks Step 2 provider linking after Step 1 password verification", async () => {
    const verifySpy = vi.spyOn(authApi, "verifyOAuthPasswordReauth").mockResolvedValue(undefined);
    const user = userEvent.setup();
    renderWithClient(<AccountSecurityPage />);

    const linkGithub = screen.getByRole("button", { name: "Link GitHub" });
    const linkGoogle = screen.getByRole("button", { name: "Link Google" });
    expect(linkGithub).toBeDisabled();
    expect(linkGoogle).toBeDisabled();

    await user.type(screen.getByLabelText("Current password"), "ValidPassword-1234");
    await user.click(screen.getByRole("button", { name: "Verify password" }));

    expect(verifySpy).toHaveBeenCalledWith("ValidPassword-1234");
    expect(await screen.findByText(/Identity verified\./i)).toBeInTheDocument();
    expect(linkGithub).toBeEnabled();
    expect(linkGoogle).toBeEnabled();
  });
});
