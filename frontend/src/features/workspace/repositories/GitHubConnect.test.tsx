import { cleanup, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import type { AccessContext } from "@/api/authApi";
import { apiClient } from "@/api/client/axiosInstance";
import { ApiProblemError } from "@/api/client/problem";
import {
  rememberPendingGitHubContext,
  resolvePendingGitHubWorkspace,
} from "@/api/client/sessionConnections";
import * as githubIntegrationApi from "@/api/githubIntegrationApi";
import * as repositoryGrantApi from "@/api/repositoryGrantApi";
import { AppProviders } from "@/app/App";
import { createAppQueryClient } from "@/app/queryClient";
import { AppRoutes } from "@/app/router";
import { clearSession } from "@/auth/session";
import { GitHubConnectPanel } from "@/features/workspace/repositories/GitHubConnectPanel";

const LEAD_ID = "99999999-9999-4999-8999-999999999999";
const TENANT_ID = "22222222-2222-4222-8222-222222222222";
const WS_ID = "33333333-3333-4333-8333-333333333333";
const OTHER_WS_ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const CTX_ID = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const CONN_ID = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
const MEMBERSHIP_ID = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";

function buildLeadContext(extraGrants: AccessContext["workspaceGrants"] = []): AccessContext {
  return {
    identityId: LEAD_ID,
    tenantId: TENANT_ID,
    authzRevision: 1,
    evaluatedAt: "2026-12-09T03:00:00Z",
    tenantRoles: [],
    tenantPermissions: [],
    workspaceGrants: [
      {
        workspaceId: WS_ID,
        workspaceName: "Platform Docs",
        workspaceMembershipId: MEMBERSHIP_ID,
        roles: ["TECHNICAL_LEAD"],
        permissions: ["WORKSPACE_VIEW", "DOCUMENT_READ", "REPOSITORY_CONNECT"],
        repositoryIds: [],
        repositoryGrantStatuses: [],
      },
      ...extraGrants,
    ],
  };
}

function buildAuthView(status: "NONE" | "AUTHORIZED" = "AUTHORIZED", contextId?: string) {
  return {
    workspaceId: WS_ID,
    integrationType: "GITHUB_APP" as const,
    app: {
      appId: "101",
      slug: "livingdocs-app",
      name: "LivingDocs GitHub App",
      installationUrl: "https://github.com/apps/livingdocs-app/installations/new",
    },
    requirementsRevision: "rev-1",
    requiredPermissions: [],
    requiredEvents: [],
    context: status === "AUTHORIZED" ? { status, contextId } : { status },
    verification: {
      status:
        status === "AUTHORIZED"
          ? ("INSTALLATION_SELECTION_REQUIRED" as const)
          : ("USER_AUTHORIZATION_REQUIRED" as const),
    },
  };
}

function createTestQueryClient() {
  const client = createAppQueryClient();
  const defaults = client.getDefaultOptions();
  client.setDefaultOptions({
    ...defaults,
    queries: { ...defaults.queries, retryDelay: 0 },
  });
  return client;
}

async function signInAtRoute(initialEntry: string, ctx = buildLeadContext()) {
  vi.spyOn(authApi, "loginWithPassword").mockResolvedValue({
    accessToken: "jwt-lead",
    tokenType: "Bearer",
    expiresIn: 900,
  });
  vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(ctx);

  render(
    <AppProviders client={createTestQueryClient()}>
      <MemoryRouter initialEntries={[initialEntry]}>
        <AppRoutes />
      </MemoryRouter>
    </AppProviders>,
  );

  const user = userEvent.setup();
  await user.type(screen.getByLabelText("Email"), "lead@livingdocs.io");
  await user.type(screen.getByLabelText("Password"), "ValidPassword-1234");
  await user.click(screen.getByRole("button", { name: "Sign in" }));
  return user;
}

describe("GitHub Authorization & Repository Connection flow", () => {
  afterEach(() => {
    cleanup();
    document.cookie = "ld_csrf=; Max-Age=0; Path=/";
    clearSession();
    window.sessionStorage.clear();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("refetches stale tracked-branch configuration and saves against the refreshed revision", async () => {
    vi.spyOn(githubIntegrationApi, "getGitHubAuthorization").mockResolvedValue(buildAuthView("NONE"));
    vi.spyOn(githubIntegrationApi, "listAllWorkspaceRepositoryConnections").mockResolvedValue([
      { repositoryConnectionId: CONN_ID, repositoryFullName: "fixture/repo", defaultBranch: "main", status: "ACTIVE" },
    ]);
    vi.spyOn(repositoryGrantApi, "listRepositoryGrants").mockResolvedValue([]);
    const originalAdapter = apiClient.defaults.adapter;
    let configuration = {
      repositoryConnectionId: CONN_ID, defaultBranch: "main", trackedBranches: ["refs/heads/main"], configRevision: "v1:1:1",
    };
    const writes: unknown[] = [];
    let reads = 0;
    apiClient.defaults.adapter = async (config) => {
      if (config.url !== `/api/v1/repositories/${CONN_ID}/tracked-branches`) {
        throw new ApiProblemError({ status: 404, code: "NOT_FOUND" });
      }
      if (config.method === "put") {
        const body = JSON.parse(config.data);
        writes.push(body);
        if (writes.length === 1) {
          configuration = { ...configuration, trackedBranches: ["refs/heads/main", "refs/heads/stable"], configRevision: "v1:1:2" };
          throw new ApiProblemError({ status: 409, code: "CONFIG_CHANGED" });
        }
        configuration = { ...configuration, trackedBranches: body.trackedBranches, configRevision: "v1:1:3" };
      } else {
        reads++;
      }
      return { config, headers: {}, status: 200, statusText: "OK",
        data: { code: "TRACKED_BRANCHES_READ", message: "OK", data: configuration },
      };
    };
    try {
      const user = await signInAtRoute("/login");
      await user.click(await screen.findByRole("link", { name: "Repositories" }));
      await user.click(await screen.findByRole("button", { name: "Inspect" }));
      expect(await screen.findByText("refs/heads/main")).toBeVisible();
      const branch = screen.getByLabelText("Add Tracked Branch Ref");
      const save = screen.getByRole("button", { name: "Save Branches" });
      await user.type(branch, "release/*");
      expect(save).toBeDisabled();
      await user.clear(branch);
      await user.type(branch, "refs/heads/release");
      await user.click(save);
      expect(await screen.findByText(/review the refreshed list/i)).toBeVisible();
      expect(await screen.findByText("refs/heads/stable")).toBeVisible();
      expect(branch).toHaveValue("refs/heads/release");
      expect(writes).toHaveLength(1);
      await user.click(save);
      expect(await screen.findByText("refs/heads/release")).toBeVisible();
      expect(writes).toEqual([
        { trackedBranches: ["refs/heads/main", "refs/heads/release"], expectedConfigRevision: "v1:1:1" },
        { trackedBranches: ["refs/heads/main", "refs/heads/stable", "refs/heads/release"], expectedConfigRevision: "v1:1:2" },
      ]);
      await waitFor(() => expect(reads).toBe(3));
    } finally {
      apiClient.defaults.adapter = originalAdapter;
    }
  });

  it("starts GitHub authorization, persists pending context, returns from callback, paginates, connects repo, and prefills RequestGrantDialog", async () => {
    vi.spyOn(githubIntegrationApi, "getGitHubAuthorization").mockResolvedValue(
      buildAuthView("NONE"),
    );
    const startSpy = vi
      .spyOn(githubIntegrationApi, "startGitHubAuthorizationContext")
      .mockResolvedValue({
        contextId: CTX_ID,
        expiresAt: "2099-12-09T10:00:00Z",
        authorizationUrl: "https://github.com/login/oauth/authorize?state=abc",
        installationUrl: "https://github.com/apps/livingdocs-app/installations/new",
      });
    const redirectSpy = vi.fn();

    render(
      <AppProviders client={createTestQueryClient()}>
        <MemoryRouter>
          <GitHubConnectPanel
            workspaceId={WS_ID}
            onRedirect={redirectSpy}
          />
        </MemoryRouter>
      </AppProviders>,
    );

    const user1 = userEvent.setup();
    await user1.click(await screen.findByRole("button", { name: "Authorize with GitHub" }));
    expect(startSpy).toHaveBeenCalledWith(WS_ID);
    expect(redirectSpy).toHaveBeenCalledWith("https://github.com/login/oauth/authorize?state=abc");
    expect(resolvePendingGitHubWorkspace(CTX_ID)).toBe(WS_ID);

    cleanup();
    vi.restoreAllMocks();

    vi.spyOn(githubIntegrationApi, "getGitHubAuthorization").mockResolvedValue(
      buildAuthView("AUTHORIZED", CTX_ID),
    );
    vi.spyOn(githubIntegrationApi, "listAllWorkspaceRepositoryConnections").mockResolvedValue([]);
    vi.spyOn(repositoryGrantApi, "listRepositoryGrants").mockResolvedValue([]);
    const instSpy = vi
      .spyOn(githubIntegrationApi, "listGitHubInstallations")
      .mockImplementation(async (_ctxId, page = 1) =>
        page === 1
          ? {
              page: 1,
              hasNext: true,
              items: [
                {
                  installationId: "111",
                  accountId: "1",
                  accountLogin: "acme-org-p1",
                  repositorySelection: "SELECTED",
                  suspended: false,
                },
              ],
            }
          : {
              page: 2,
              hasNext: false,
              items: [
                {
                  installationId: "222",
                  accountId: "2",
                  accountLogin: "acme-org-p2",
                  repositorySelection: "ALL",
                  suspended: false,
                },
              ],
            },
      );
    const repoSpy = vi
      .spyOn(githubIntegrationApi, "listGitHubRepositories")
      .mockImplementation(async (_ctxId, _instId, page = 1) =>
        page === 1
          ? {
              page: 1,
              hasNext: true,
              items: [{ repositoryId: "501", fullName: "acme/service-api", canRead: true }],
            }
          : {
              page: 2,
              hasNext: false,
              items: [{ repositoryId: "502", fullName: "acme/platform-docs", canRead: true }],
            },
      );
    const connectSpy = vi
      .spyOn(githubIntegrationApi, "connectWorkspaceRepository")
      .mockResolvedValue({
        reused: false,
        connection: {
          repositoryConnectionId: CONN_ID,
          workspaceId: WS_ID,
          githubConnectionId: "gc-1",
          externalRepoId: "502",
          repositoryFullName: "acme/platform-docs",
          defaultBranch: "main",
          status: "ACTIVE",
          createdAt: "2026-12-09T03:00:00Z",
          updatedAt: "2026-12-09T03:00:00Z",
        },
      });

    document.cookie = "ld_csrf=test-csrf; Path=/";
    vi.stubGlobal("navigator", {
      locks: { request: (_name: string, run: () => Promise<unknown>) => run() },
    });
    vi.spyOn(authApi, "refreshBrowserSession").mockResolvedValue("jwt-lead");
    vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(buildLeadContext());

    render(
      <AppProviders client={createTestQueryClient()}>
        <MemoryRouter initialEntries={[`/integrations/github/complete?contextId=${CTX_ID}`]}>
          <AppRoutes />
        </MemoryRouter>
      </AppProviders>,
    );

    const user2 = userEvent.setup();

    await screen.findByText("acme-org-p1");
    const nextButtons = screen.getAllByRole("button", { name: "Next" });
    await user2.click(nextButtons[0]);

    expect(await screen.findByText("acme-org-p2")).toBeInTheDocument();
    expect(instSpy).toHaveBeenCalledWith(CTX_ID, 2);

    await user2.click(screen.getByLabelText(/acme-org-p2/i));
    expect(await screen.findByText("acme/service-api")).toBeInTheDocument();

    const updatedNextButtons = screen.getAllByRole("button", { name: "Next" });
    await user2.click(updatedNextButtons[1]);

    expect(await screen.findByText("acme/platform-docs")).toBeInTheDocument();
    expect(repoSpy).toHaveBeenCalledWith(CTX_ID, "222", 2);

    await user2.click(screen.getByLabelText("acme/platform-docs"));
    await user2.click(screen.getByRole("button", { name: "Connect Repository" }));

    expect(await screen.findByText("Connected acme/platform-docs.")).toBeInTheDocument();
    expect(connectSpy).toHaveBeenCalledWith(WS_ID, {
      authorizationContextId: CTX_ID,
      installationId: "222",
      installationPage: 2,
      githubRepositoryId: "502",
      repositoryPage: 2,
    });

    const requestAccessButtons = screen.getAllByRole("button", { name: "Request Access" });
    await user2.click(requestAccessButtons[requestAccessButtons.length - 1]);

    expect(screen.getByLabelText("Repository Connection ID")).toHaveValue(CONN_ID);
  }, 15_000);

  it("shows already-connected notice cleanly when API-047 returns 200 REPOSITORY_CONNECTION_REUSED", async () => {
    vi.spyOn(githubIntegrationApi, "getGitHubAuthorization").mockResolvedValue(
      buildAuthView("AUTHORIZED", CTX_ID),
    );
    vi.spyOn(githubIntegrationApi, "listGitHubInstallations").mockResolvedValue({
      page: 1,
      hasNext: false,
      items: [
        {
          installationId: "111",
          accountId: "1",
          accountLogin: "acme-org",
          repositorySelection: "ALL",
          suspended: false,
        },
      ],
    });
    vi.spyOn(githubIntegrationApi, "listGitHubRepositories").mockResolvedValue({
      page: 1,
      hasNext: false,
      items: [{ repositoryId: "501", fullName: "acme/docs", canRead: true }],
    });
    vi.spyOn(githubIntegrationApi, "connectWorkspaceRepository").mockResolvedValue({
      reused: true,
      connection: {
        repositoryConnectionId: CONN_ID,
        workspaceId: WS_ID,
        githubConnectionId: "gc-1",
        externalRepoId: "501",
        repositoryFullName: "acme/docs",
        defaultBranch: "main",
        status: "ACTIVE",
        createdAt: "2026-12-09T03:00:00Z",
        updatedAt: "2026-12-09T03:00:00Z",
      },
    });
    vi.spyOn(repositoryGrantApi, "listRepositoryGrants").mockResolvedValue([]);

    render(
      <AppProviders client={createTestQueryClient()}>
        <MemoryRouter>
          <GitHubConnectPanel
            workspaceId={WS_ID}
            initialContextId={CTX_ID}
          />
        </MemoryRouter>
      </AppProviders>,
    );

    const user = userEvent.setup();
    await user.click(await screen.findByLabelText(/acme-org/i));
    await user.click(await screen.findByLabelText("acme/docs"));
    await user.click(screen.getByRole("button", { name: "Connect Repository" }));

    expect(
      await screen.findByText("acme/docs is already connected to this workspace."),
    ).toBeInTheDocument();
  });

  it("keeps the Repository Grants table working when GitHub config returns 503 GITHUB_AUTHORIZATION_CONFIG_UNAVAILABLE", async () => {
    vi.spyOn(githubIntegrationApi, "getGitHubAuthorization").mockRejectedValue(
      new ApiProblemError({ status: 503, code: "GITHUB_AUTHORIZATION_CONFIG_UNAVAILABLE" }),
    );
    vi.spyOn(githubIntegrationApi, "listAllWorkspaceRepositoryConnections").mockResolvedValue([]);
    vi.spyOn(repositoryGrantApi, "listRepositoryGrants").mockResolvedValue([
      {
        grantId: "gr-1",
        tenantId: TENANT_ID,
        workspaceId: WS_ID,
        workspaceMembershipId: MEMBERSHIP_ID,
        repositoryConnectionId: CONN_ID,
        status: "ACTIVE",
        verificationStatus: "VERIFIED",
        verificationSource: null,
        effectiveReason: null,
        effective: true,
        verifiedBindingRevision: 1,
        verifiedAt: "2026-12-09T02:00:00Z",
        endedAt: null,
      },
    ]);

    const user = await signInAtRoute("/login");
    await screen.findByRole("heading", { name: "Workspace Overview" });
    await user.click(screen.getByRole("link", { name: "Repositories" }));

    expect(
      await screen.findByText("GitHub repository connection is not configured in this environment."),
    ).toBeInTheDocument();
    expect(await screen.findByText("Verified")).toBeInTheDocument();
  });

  it("shows workspace fallback picker on /integrations/github/complete when sessionStorage entry is missing", async () => {
    vi.spyOn(githubIntegrationApi, "getGitHubAuthorization").mockResolvedValue(
      buildAuthView("AUTHORIZED", CTX_ID),
    );
    vi.spyOn(githubIntegrationApi, "listGitHubInstallations").mockResolvedValue({
      page: 1,
      hasNext: false,
      items: [],
    });
    vi.spyOn(githubIntegrationApi, "listAllWorkspaceRepositoryConnections").mockResolvedValue([]);
    vi.spyOn(repositoryGrantApi, "listRepositoryGrants").mockResolvedValue([]);

    const ctx = buildLeadContext([
      {
        workspaceId: OTHER_WS_ID,
        workspaceName: "Other Workspace",
        workspaceMembershipId: "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee",
        roles: ["TECHNICAL_LEAD"],
        permissions: ["WORKSPACE_VIEW", "REPOSITORY_CONNECT"],
        repositoryIds: [],
        repositoryGrantStatuses: [],
      },
    ]);

    document.cookie = "ld_csrf=test-csrf; Path=/";
    vi.stubGlobal("navigator", {
      locks: { request: (_name: string, run: () => Promise<unknown>) => run() },
    });
    vi.spyOn(authApi, "refreshBrowserSession").mockResolvedValue("jwt-lead");
    vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(ctx);

    render(
      <AppProviders client={createTestQueryClient()}>
        <MemoryRouter initialEntries={[`/integrations/github/complete?contextId=${CTX_ID}`]}>
          <AppRoutes />
        </MemoryRouter>
      </AppProviders>,
    );

    const user = userEvent.setup();

    expect(
      await screen.findByRole("heading", { name: "Complete GitHub Connection" }),
    ).toBeInTheDocument();
    await user.selectOptions(screen.getByLabelText("Workspace"), OTHER_WS_ID);
    await user.click(screen.getByRole("button", { name: "Continue to Repositories" }));

    await waitFor(() =>
      expect(screen.getByRole("heading", { name: "Repositories" })).toBeInTheDocument(),
    );
  });

  it("cancels an active GitHub authorization context and clears pending state", async () => {
    vi.spyOn(githubIntegrationApi, "getGitHubAuthorization").mockResolvedValue(
      buildAuthView("AUTHORIZED", CTX_ID),
    );
    vi.spyOn(githubIntegrationApi, "listGitHubInstallations").mockResolvedValue({
      page: 1,
      hasNext: false,
      items: [],
    });
    const cancelSpy = vi
      .spyOn(githubIntegrationApi, "cancelGitHubAuthorizationContext")
      .mockResolvedValue(undefined);

    render(
      <AppProviders client={createTestQueryClient()}>
        <MemoryRouter>
          <GitHubConnectPanel
            workspaceId={WS_ID}
            initialContextId={CTX_ID}
          />
        </MemoryRouter>
      </AppProviders>,
    );

    const user = userEvent.setup();
    await user.click(await screen.findByRole("button", { name: "Cancel Authorization" }));

    expect(cancelSpy).toHaveBeenCalledWith(CTX_ID);
    expect(await screen.findByText("GitHub authorization session cancelled.")).toBeInTheDocument();
    expect(resolvePendingGitHubWorkspace(CTX_ID)).toBeNull();
  });

  it("auto-resets a stale GitHub authorization context and recovers to Authorize with GitHub", async () => {
    rememberPendingGitHubContext(CTX_ID, WS_ID, "2099-12-09T10:00:00Z");

    const authSpy = vi
      .spyOn(githubIntegrationApi, "getGitHubAuthorization")
      .mockImplementation(async (params) => {
        if (params.authorizationContextId) {
          throw new ApiProblemError({
            status: 409,
            code: "AUTHORIZATION_CONTEXT_CONSUMED",
          });
        }
        return buildAuthView("NONE");
      });

    render(
      <AppProviders client={createTestQueryClient()}>
        <MemoryRouter>
          <GitHubConnectPanel
            workspaceId={WS_ID}
            initialContextId={CTX_ID}
          />
        </MemoryRouter>
      </AppProviders>,
    );

    expect(
      await screen.findByText(
        "This GitHub authorization session was already used or cancelled. Start authorization again.",
      ),
    ).toBeInTheDocument();
    expect(
      await screen.findByRole("button", { name: "Authorize with GitHub" }),
    ).toBeInTheDocument();
    expect(resolvePendingGitHubWorkspace(CTX_ID)).toBeNull();
    expect(authSpy).toHaveBeenCalledTimes(2);
  });

  it("loads persisted connected repositories via API-048 for Consumer and Admin views and labels grants", async () => {
    vi.spyOn(githubIntegrationApi, "listAllWorkspaceRepositoryConnections").mockResolvedValue([
      {
        repositoryConnectionId: CONN_ID,
        repositoryFullName: "acme/platform-docs",
        defaultBranch: "refs/heads/main",
        status: "ACTIVE",
      },
    ]);
    vi.spyOn(repositoryGrantApi, "listRepositoryGrants").mockResolvedValue([
      {
        grantId: "gr-1",
        tenantId: TENANT_ID,
        workspaceId: WS_ID,
        workspaceMembershipId: MEMBERSHIP_ID,
        repositoryConnectionId: CONN_ID,
        status: "ACTIVE",
        verificationStatus: "VERIFIED",
        verificationSource: null,
        effectiveReason: null,
        effective: true,
        verifiedBindingRevision: 1,
        verifiedAt: "2026-12-09T02:00:00Z",
        endedAt: null,
      },
    ]);

    const consumerCtx: AccessContext = {
      identityId: LEAD_ID,
      tenantId: TENANT_ID,
      authzRevision: 1,
      evaluatedAt: "2026-12-10T03:00:00Z",
      tenantRoles: [],
      tenantPermissions: [],
      workspaceGrants: [
        {
          workspaceId: WS_ID,
          workspaceName: "Platform Docs",
          workspaceMembershipId: MEMBERSHIP_ID,
          roles: ["DEVELOPER"],
          permissions: ["WORKSPACE_VIEW", "DOCUMENT_READ", "DOCUMENT_AUTHOR"],
          repositoryIds: [CONN_ID],
          repositoryGrantStatuses: [],
        },
      ],
    };

    const user = await signInAtRoute("/login", consumerCtx);
    await screen.findByRole("heading", { name: "Workspace Overview" });
    await user.click(screen.getByRole("link", { name: "Repositories" }));

    expect(await screen.findByRole("heading", { name: /Connected Repositories \(1\)/ })).toBeInTheDocument();
    expect((await screen.findAllByText("acme/platform-docs")).length).toBeGreaterThanOrEqual(2);
    expect(screen.getByText("refs/heads/main")).toBeInTheDocument();
    expect(screen.queryByText("Connect GitHub Repository")).not.toBeInTheDocument();
    expect(screen.queryByRole("columnheader", { name: "Updated" })).not.toBeInTheDocument();
  });

  it("shows ErrorState for Connected Repositories when API-048 fails while keeping grants table usable", async () => {
    vi.spyOn(githubIntegrationApi, "getGitHubAuthorization").mockResolvedValue(buildAuthView("NONE"));
    vi.spyOn(githubIntegrationApi, "listAllWorkspaceRepositoryConnections").mockRejectedValue(
      new ApiProblemError({ status: 503, code: "REPOSITORY_PERSISTENCE_UNAVAILABLE" }),
    );
    vi.spyOn(repositoryGrantApi, "listRepositoryGrants").mockResolvedValue([
      {
        grantId: "gr-1",
        tenantId: TENANT_ID,
        workspaceId: WS_ID,
        workspaceMembershipId: MEMBERSHIP_ID,
        repositoryConnectionId: CONN_ID,
        status: "ACTIVE",
        verificationStatus: "VERIFIED",
        verificationSource: null,
        effectiveReason: null,
        effective: true,
        verifiedBindingRevision: 1,
        verifiedAt: "2026-12-09T02:00:00Z",
        endedAt: null,
      },
    ]);

    const user = await signInAtRoute("/login");
    await screen.findByRole("heading", { name: "Workspace Overview" });
    await user.click(screen.getByRole("link", { name: "Repositories" }));

    expect(
      await screen.findByText("Repository connection service is temporarily unavailable. Please try again shortly."),
    ).toBeInTheDocument();
    expect(await screen.findByText("Verified")).toBeInTheDocument();
  });
});
