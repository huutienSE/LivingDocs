import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import * as githubIntegrationApi from "@/api/githubIntegrationApi";
import * as intelligenceApi from "@/api/intelligenceApi";
import { WorkspaceAnalysisHubPage } from "@/features/workspace/intelligence/WorkspaceAnalysisHubPage";
import { WorkspaceDriftHubPage } from "@/features/workspace/intelligence/WorkspaceDriftHubPage";
import { WorkspaceKnowledgePage } from "@/features/workspace/knowledge/WorkspaceKnowledgePage";

const WS_ID = "ws-hub-1";
const REPO_ID = "repo-hub-1";

vi.mock("@/auth/AuthProvider", () => ({
  useAuth: () => ({
    accessContext: {
      identityId: "user-1",
      tenantId: "tenant-1",
      workspaceGrants: [
        {
          workspaceId: WS_ID,
          workspaceName: "Core Payments",
          roles: ["TECHNICAL_LEAD"],
          permissions: ["WORKSPACE_VIEW", "ANALYSIS_READ", "ANALYSIS_TRIGGER", "DRIFT_READ"],
          repositoryIds: [REPO_ID],
          repositoryGrantStatuses: [],
        },
      ],
    },
  }),
}));

function renderHub(path: string, element: React.ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[path]}>
        <Routes>
          <Route path="/workspaces/:workspaceId/*" element={element} />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("Workspace Hub pages", () => {
  afterEach(() => vi.restoreAllMocks());

  it("keeps the Knowledge deep link available with a planned state and a Documents link", () => {
    renderHub(`/workspaces/${WS_ID}/knowledge`, <WorkspaceKnowledgePage />);
    expect(screen.getByText("Knowledge Search is planned")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Go to Documents" }))
      .toHaveAttribute("href", `/workspaces/${WS_ID}/documents`);
    expect(screen.queryByRole("textbox")).toBeNull();
  });

  it("exposes drift readback while policy and dependency controls are deferred", async () => {
    vi.spyOn(githubIntegrationApi, "listAllWorkspaceRepositoryConnections").mockResolvedValue([
      {
        repositoryConnectionId: REPO_ID,
        repositoryFullName: "acme/payments-api",
        defaultBranch: "main",
        status: "ACTIVE",
      },
    ]);
    vi.spyOn(intelligenceApi, "listDriftIssues").mockResolvedValue({
      items: [],
      page: 0,
      size: 20,
      totalElements: 0,
    });
    renderHub(`/workspaces/${WS_ID}/drift-issues`, <WorkspaceDriftHubPage />);
    expect(await screen.findByText("No drift issues found")).toBeInTheDocument();
    expect(screen.queryByRole("tab", { name: "Metrics & Drift Policy" })).toBeNull();
    expect(screen.queryByRole("tab", { name: "Code Entities & Dependencies" })).toBeNull();
  });

  it("displays repository selector and analysis jobs on WorkspaceAnalysisHubPage", async () => {
    vi.spyOn(githubIntegrationApi, "listAllWorkspaceRepositoryConnections").mockResolvedValue([
      {
        repositoryConnectionId: REPO_ID,
        repositoryFullName: "acme/payments-api",
        defaultBranch: "main",
        status: "ACTIVE",
      },
    ]);
    vi.spyOn(intelligenceApi, "listAnalysisJobs").mockResolvedValue({
      items: [
        {
          jobId: "job-11112222",
          repositoryId: REPO_ID,
          workspaceId: WS_ID,
          sourceBinding: {
            repositoryConnectionId: REPO_ID,
            targetKind: "TRACKED_BRANCH",
            targetRef: "refs/heads/main",
            targetSha: "8f4c12abcdef",
            comparisonBeforeSha: null,
          },
          comparisonIntent: "INITIAL_ASSESSMENT",
          status: "COMPLETED",
          resultDisposition: "APPLIED_CURRENT",
          processingStatus: "COMPLETE",
          overallOutcome: "NO_IMPACT",
          evidenceStatus: "VERIFIED",
          coverageSummary: {},
          safeDiagnostics: [],
          createdAt: "2026-12-11T00:00:00Z",
          updatedAt: "2026-12-11T00:00:05Z",
        },
      ],
      page: 0,
      size: 20,
      totalElements: 1,
    });

    renderHub(`/workspaces/${WS_ID}/analysis-jobs`, <WorkspaceAnalysisHubPage />);

    expect(await screen.findByText("Jobs (1)")).toBeInTheDocument();
    expect(await screen.findByRole("option", { name: "acme/payments-api" })).toBeInTheDocument();
    expect(screen.getByText("refs/heads/main")).toBeInTheDocument();
  });
});
