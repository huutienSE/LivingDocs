import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import { ApiProblemError } from "@/api/client/problem";
import * as githubIntegrationApi from "@/api/githubIntegrationApi";
import * as intelligenceApi from "@/api/intelligenceApi";
import * as workspaceExtendedApi from "@/api/workspaceExtendedApi";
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

  it("degrades calmly on 501 for WorkspaceKnowledgePage and renders results when active", async () => {
    vi.spyOn(workspaceExtendedApi, "searchWorkspaceKnowledge").mockRejectedValueOnce(
      new ApiProblemError({ status: 501, code: "NOT_IMPLEMENTED" }),
    );
    vi.spyOn(workspaceExtendedApi, "listLinkedCodeEntities").mockRejectedValueOnce(
      new ApiProblemError({ status: 501, code: "NOT_IMPLEMENTED" }),
    );

    const view = renderHub(`/workspaces/${WS_ID}/knowledge`, <WorkspaceKnowledgePage />);
    expect(
      await screen.findByText(/Knowledge Search and Linked Code Index are read-only/i),
    ).toBeInTheDocument();
    view.unmount();

    vi.spyOn(workspaceExtendedApi, "searchWorkspaceKnowledge").mockResolvedValue([
      {
        documentId: "doc-1",
        title: "Payments API Guide",
        collectionName: "API Reference",
        excerpt: "Capture and refund guide.",
        freshnessStatus: "SYNCED",
      },
    ]);
    vi.spyOn(workspaceExtendedApi, "listLinkedCodeEntities").mockResolvedValue([
      {
        entityId: "ent-1",
        symbol: "RefundController#createRefund",
        documentTitle: "Payments API Guide",
        driftStatus: "SYNCED",
      },
    ]);

    renderHub(`/workspaces/${WS_ID}/knowledge`, <WorkspaceKnowledgePage />);
    expect((await screen.findAllByText("Payments API Guide")).length).toBeGreaterThan(0);
    expect(screen.getByText("RefundController#createRefund")).toBeInTheDocument();
  });

  it("supports WorkspaceDriftHubPage subtabs for Policy fallback and Code Dependency Explorer", async () => {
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
    vi.spyOn(workspaceExtendedApi, "getDriftPolicy").mockRejectedValue(
      new ApiProblemError({ status: 501, code: "NOT_IMPLEMENTED" }),
    );
    vi.spyOn(workspaceExtendedApi, "listCodeEntities").mockResolvedValue([
      {
        entityId: "e-1",
        symbol: "RefundController#createRefund",
        kind: "HTTP Endpoint",
        sourcePath: "payments/RefundController.java",
        linkedDocumentCount: 1,
      },
    ]);
    vi.spyOn(workspaceExtendedApi, "getCodeDependencies").mockResolvedValue([
      {
        focusSymbol: "RefundController#createRefund",
        upstreamCallers: ["ApiGatewayRoute"],
        downstreamDependencies: ["RefundService#process"],
      },
    ]);

    const user = userEvent.setup();
    renderHub(`/workspaces/${WS_ID}/drift-issues`, <WorkspaceDriftHubPage />);
    expect(await screen.findByText("No drift issues found")).toBeInTheDocument();

    await user.click(screen.getByRole("tab", { name: "Metrics & Drift Policy" }));
    expect(
      await screen.findByText(/Drift policy management is currently in read-only mode/i),
    ).toBeInTheDocument();

    await user.click(screen.getByRole("tab", { name: "Code Entities & Dependencies" }));
    expect(await screen.findByText("ApiGatewayRoute")).toBeInTheDocument();
    expect(screen.getByText("RefundService#process")).toBeInTheDocument();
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
    expect(screen.getByRole("option", { name: "acme/payments-api" })).toBeInTheDocument();
    expect(screen.getByText("refs/heads/main")).toBeInTheDocument();
  });
});
