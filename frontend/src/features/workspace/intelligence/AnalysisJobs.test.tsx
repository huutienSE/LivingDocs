import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiProblemError } from "@/api/client/problem";
import * as intelligenceApi from "@/api/intelligenceApi";
import type { AnalysisJobView } from "@/api/intelligenceApi";
import { AnalysisJobsPage } from "@/features/workspace/intelligence/AnalysisJobsPage";

const WS_ID = "33333333-3333-4333-8333-333333333333";
const REPO_ID = "22222222-2222-4222-8222-222222222222";
const JOB_ID = "11111111-1111-4111-8111-111111111111";
const SHA = "0123456789abcdef0123456789abcdef01234567";

let permissions: string[] = ["WORKSPACE_VIEW", "ANALYSIS_READ"];

vi.mock("@/auth/AuthProvider", () => ({
  useAuth: () => ({
    accessContext: {
      workspaceGrants: [{ workspaceId: WS_ID, roles: ["DEVELOPER"], permissions }],
    },
  }),
}));

function job(overrides: Partial<AnalysisJobView> = {}): AnalysisJobView {
  return {
    jobId: JOB_ID,
    repositoryId: REPO_ID,
    workspaceId: WS_ID,
    sourceBinding: {
      repositoryConnectionId: REPO_ID,
      targetKind: "PULL_REQUEST",
      targetRef: "refs/pull/42/head",
      targetSha: SHA,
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
    createdAt: "2026-12-11T03:00:00Z",
    updatedAt: "2026-12-11T03:00:05Z",
    ...overrides,
  };
}

function renderPage() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[`/workspaces/${WS_ID}/repositories/${REPO_ID}/analysis-jobs`]}>
        <Routes>
          <Route
            path="/workspaces/:workspaceId/repositories/:repositoryId/analysis-jobs"
            element={<AnalysisJobsPage />}
          />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("AnalysisJobsPage (LIV-126)", () => {
  beforeEach(() => {
    permissions = ["WORKSPACE_VIEW", "ANALYSIS_READ"];
  });
  afterEach(() => vi.restoreAllMocks());

  it("shows the real job id, target SHA and lifecycle status for the repository", async () => {
    const list = vi.spyOn(intelligenceApi, "listAnalysisJobs").mockResolvedValue({
      items: [job({ status: "QUEUED", overallOutcome: null, processingStatus: null, evidenceStatus: null })],
      page: 0,
      size: 20,
      totalElements: 1,
    });
    renderPage();

    expect(await screen.findByText("Jobs (1)")).toBeInTheDocument();
    expect(list).toHaveBeenCalledWith(REPO_ID, { page: 0, size: 20 });
    expect(screen.getByText("11111111")).toBeInTheDocument();
    expect(screen.getByText("01234567")).toBeInTheDocument();
    expect(screen.getByText("Queued")).toBeInTheDocument();
  });

  it("renders a NO_IMPACT job as 'no drift' with its evidence", async () => {
    vi.spyOn(intelligenceApi, "listAnalysisJobs").mockResolvedValue({
      items: [job()],
      page: 0,
      size: 20,
      totalElements: 1,
    });
    vi.spyOn(intelligenceApi, "getAnalysisJob").mockResolvedValue(job());
    vi.spyOn(intelligenceApi, "getAnalysisJobEvidence").mockResolvedValue({
      jobId: JOB_ID,
      overallOutcome: "NO_IMPACT",
      evidenceStatus: "VERIFIED",
      items: [
        {
          findingId: "66666666-6666-4666-8666-666666666666",
          driftIssueId: null,
          unitDisposition: "EVALUATED",
          impactOutcome: "NO_IMPACT",
          driftClassification: null,
          severityStatus: "SEVERITY_NOT_EVALUATED",
          severity: null,
          issueAdmission: "NOT_APPLICABLE",
          primaryReason: "WHITESPACE_ONLY_CHANGE",
          evidenceStatus: "VERIFIED",
          location: { sourcePath: "src/main/java/com/example/OrderService.java" },
        },
      ],
    });
    renderPage();

    const user = userEvent.setup();
    await user.click(await screen.findByText("11111111"));

    expect(await screen.findByText("src/main/java/com/example/OrderService.java")).toBeInTheDocument();
    expect(screen.getAllByText("Không có drift (no impact)").length).toBeGreaterThan(0);
    expect(screen.getByText("Severity not evaluated")).toBeInTheDocument();
  });

  it.each([
    ["PREVIEW", "PR preview", null, false],
    ["DRAFT_CREATED", "Draft Created", "44444444-4444-4444-8444-444444444444", true],
  ] as const)("shows scoped AI workflow result for %s", async (state, label, draftVersionId, needsAttention) => {
    vi.spyOn(intelligenceApi, "listAnalysisJobs").mockResolvedValue({
      items: [job()], page: 0, size: 20, totalElements: 1,
    });
    vi.spyOn(intelligenceApi, "getAnalysisJob").mockResolvedValue(job({
      aiWorkflow: {
        state, draftVersionId, needsAttention, reason: null, confidenceBand: "MEDIUM",
        verdict: "BEHAVIOR_MISMATCH", executionId: "55555555-5555-4555-8555-555555555555",
      },
    }));
    vi.spyOn(intelligenceApi, "getAnalysisJobEvidence").mockResolvedValue({
      jobId: JOB_ID, overallOutcome: "INCONCLUSIVE", evidenceStatus: "VERIFIED", items: [],
    });
    renderPage();

    await userEvent.setup().click(await screen.findByText("11111111"));

    expect(await screen.findByText(new RegExp(label, "i"))).toBeInTheDocument();
    if (needsAttention) expect(screen.getByText("Needs Attention")).toBeInTheDocument();
    else expect(screen.queryByText("Controlled Draft")).not.toBeInTheDocument();
    if (draftVersionId) {
      expect(screen.getByRole("link", { name: "Inspect in Staff Review" })).toHaveAttribute(
        "href",
        `/workspaces/${WS_ID}/review?versionId=${encodeURIComponent(draftVersionId)}`,
      );
      expect(screen.getByRole("link", { name: "Inspect in Approvals" })).toHaveAttribute(
        "href",
        `/workspaces/${WS_ID}/approvals?versionId=${encodeURIComponent(draftVersionId)}`,
      );
    }
  });

  it("links drift findings directly to Drift Issues and warns on LOW confidence STALE AI workflows", async () => {
    const ISSUE_ID = "99999999-9999-4999-8999-999999999999";
    vi.spyOn(intelligenceApi, "listAnalysisJobs").mockResolvedValue({
      items: [job({ overallOutcome: "ACTIONABLE" })],
      page: 0,
      size: 20,
      totalElements: 1,
    });
    vi.spyOn(intelligenceApi, "getAnalysisJob").mockResolvedValue(
      job({
        overallOutcome: "ACTIONABLE",
        aiWorkflow: {
          state: "STALE",
          draftVersionId: null,
          needsAttention: true,
          reason: "HEAD_MOVED",
          confidenceBand: "LOW",
          verdict: "INCONCLUSIVE",
          executionId: "exec-stale-1",
        },
      }),
    );
    vi.spyOn(intelligenceApi, "getAnalysisJobEvidence").mockResolvedValue({
      jobId: JOB_ID,
      overallOutcome: "ACTIONABLE",
      evidenceStatus: "VERIFIED",
      items: [
        {
          findingId: "66666666-6666-4666-8666-666666666666",
          driftIssueId: ISSUE_ID,
          unitDisposition: "EVALUATED",
          impactOutcome: "ACTIONABLE",
          driftClassification: "SIGNATURE",
          severityStatus: "EVALUATED",
          severity: "HIGH",
          issueAdmission: "SUPPORTED_BY_INITIAL_EVIDENCE",
          primaryReason: "SIGNATURE_CHANGED",
          evidenceStatus: "VERIFIED",
          location: { sourcePath: "src/main/java/com/example/OrderService.java" },
        },
      ],
    });
    renderPage();

    await userEvent.setup().click(await screen.findByText("11111111"));

    expect(
      await screen.findByText(/Automated proposal cannot bypass Staff Review or Manager Approval/i),
    ).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Open Drift Issue" })).toHaveAttribute(
      "href",
      `/workspaces/${WS_ID}/repositories/${REPO_ID}/drift-issues?issueId=${encodeURIComponent(ISSUE_ID)}`,
    );
  });

  it("does not call the API without ANALYSIS_READ", () => {
    permissions = ["WORKSPACE_VIEW"];
    const list = vi.spyOn(intelligenceApi, "listAnalysisJobs");
    renderPage();

    expect(screen.getByText("Không có quyền xem analysis jobs")).toBeInTheDocument();
    expect(list).not.toHaveBeenCalled();
  });

  it("shows an error state when the API denies the scope (403)", async () => {
    vi.spyOn(intelligenceApi, "listAnalysisJobs").mockRejectedValue(
      new ApiProblemError({ status: 403, code: "ACCESS_DENIED", detail: "Scope denied" }),
    );
    renderPage();

    expect(await screen.findByText("Unable to load data")).toBeInTheDocument();
  });

  it("shows an error state for an unknown or cross-tenant job (404)", async () => {
    vi.spyOn(intelligenceApi, "listAnalysisJobs").mockResolvedValue({
      items: [job()],
      page: 0,
      size: 20,
      totalElements: 1,
    });
    vi.spyOn(intelligenceApi, "getAnalysisJob").mockRejectedValue(
      new ApiProblemError({ status: 404, code: "ANALYSIS_JOB_NOT_FOUND", detail: "Not found" }),
    );
    renderPage();

    const user = userEvent.setup();
    await user.click(await screen.findByText("11111111"));
    expect(await screen.findAllByText("Unable to load data")).not.toHaveLength(0);
  });
});
