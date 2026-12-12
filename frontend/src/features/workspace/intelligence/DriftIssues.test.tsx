import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiProblemError } from "@/api/client/problem";
import * as intelligenceApi from "@/api/intelligenceApi";
import type { DriftIssueView } from "@/api/intelligenceApi";
import { DriftIssuesPage } from "@/features/workspace/intelligence/DriftIssuesPage";

const WS_ID = "33333333-3333-4333-8333-333333333333";
const REPO_ID = "22222222-2222-4222-8222-222222222222";
const ISSUE_ID = "55555555-5555-4555-8555-555555555555";
const DOC_ID = "44444444-4444-4444-8444-444444444444";
const SHA = "0123456789abcdef0123456789abcdef01234567";

let permissions: string[] = ["WORKSPACE_VIEW", "DRIFT_READ"];

vi.mock("@/auth/AuthProvider", () => ({
  useAuth: () => ({
    accessContext: {
      workspaceGrants: [{ workspaceId: WS_ID, roles: ["DEVELOPER"], permissions }],
    },
  }),
}));

function issue(overrides: Partial<DriftIssueView> = {}): DriftIssueView {
  return {
    driftIssueId: ISSUE_ID,
    repositoryId: REPO_ID,
    workspaceId: WS_ID,
    targetKind: "PULL_REQUEST",
    targetRef: "refs/pull/42/head",
    documentId: DOC_ID,
    documentVersion: "3",
    driftClassification: "SIGNATURE",
    severityStatus: "EVALUATED",
    severity: "HIGH",
    state: "DETECTED",
    openedAtSha: SHA,
    lastObservedSha: SHA,
    lastConsistentSha: null,
    lastObservedAt: "2026-12-11T03:00:05Z",
    revertObserved: false,
    ...overrides,
  };
}

function page(items: DriftIssueView[]) {
  return { items, page: 0, size: 20, totalElements: items.length };
}

function renderPage(
  initialPath = `/workspaces/${WS_ID}/repositories/${REPO_ID}/drift-issues`,
) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <MemoryRouter initialEntries={[initialPath]}>
        <Routes>
          <Route
            path="/workspaces/:workspaceId/repositories/:repositoryId/drift-issues"
            element={<DriftIssuesPage />}
          />
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("DriftIssuesPage (LIV-128)", () => {
  beforeEach(() => {
    permissions = ["WORKSPACE_VIEW", "DRIFT_READ"];
  });
  afterEach(() => vi.restoreAllMocks());

  it("shows evidence path, SHA and document version for the selected drift issue", async () => {
    vi.spyOn(intelligenceApi, "listDriftIssues").mockResolvedValue(page([issue()]));
    vi.spyOn(intelligenceApi, "getDriftIssue").mockResolvedValue(issue());
    vi.spyOn(intelligenceApi, "getDriftIssueEvidence").mockResolvedValue({
      driftIssueId: ISSUE_ID,
      items: [
        {
          findingId: "44444444-4444-4444-8444-444444444445",
          observationKind: "MISMATCH_DETECTED",
          evaluatedTargetSha: SHA,
          documentVersion: "3",
          documentBoundSha: "89abcdef0123456789abcdef0123456789abcdef",
          observedAt: "2026-12-11T03:00:05Z",
          impactOutcome: "ACTIONABLE",
          evidenceStatus: "VERIFIED",
          primaryReason: "SIGNATURE_CHANGED",
          location: {
            sourcePath: "src/main/java/com/example/OrderService.java",
            symbol: "OrderService.place(String)",
            startLine: 40,
            endLine: 58,
          },
        },
      ],
    });
    renderPage();

    const user = userEvent.setup();
    await user.click(await screen.findByText("55555555"));

    expect(
      await screen.findByText(/src\/main\/java\/com\/example\/OrderService\.java · OrderService\.place\(String\) · L40–58/),
    ).toBeInTheDocument();
    expect(screen.getByText(SHA, { selector: "*" }, )).toBeTruthy();
    expect(screen.getByText("Document version")).toBeInTheDocument();
    expect(screen.getAllByText("v3").length).toBeGreaterThan(0);
  });

  it("renders SEVERITY_NOT_EVALUATED without a severity level", async () => {
    vi.spyOn(intelligenceApi, "listDriftIssues").mockResolvedValue(
      page([issue({ severityStatus: "SEVERITY_NOT_EVALUATED", severity: null, driftClassification: null })]),
    );
    renderPage();

    expect(await screen.findByText("Severity not evaluated")).toBeInTheDocument();
    // The severity filter <option> is also labelled "High"; only badges (spans) must not show a level.
    expect(screen.queryByText("High", { selector: "span" })).not.toBeInTheDocument();
  });

  it("shows an accurate empty state when there is no drift", async () => {
    const list = vi.spyOn(intelligenceApi, "listDriftIssues").mockResolvedValueOnce(page([]));
    renderPage();
    expect(await screen.findByText("Không có drift issue")).toBeInTheDocument();
    expect(list).toHaveBeenCalledWith(REPO_ID, { page: 0, size: 20 });
  });

  it("labels NO_IMPACT evidence as not a drift", async () => {
    vi.spyOn(intelligenceApi, "listDriftIssues").mockResolvedValue(page([issue()]));
    vi.spyOn(intelligenceApi, "getDriftIssue").mockResolvedValue(issue());
    vi.spyOn(intelligenceApi, "getDriftIssueEvidence").mockResolvedValue({
      driftIssueId: ISSUE_ID,
      items: [
        {
          findingId: "66666666-6666-4666-8666-666666666666",
          observationKind: "CONSISTENCY_REVERTED",
          evaluatedTargetSha: SHA,
          documentVersion: "3",
          documentBoundSha: SHA,
          observedAt: "2026-12-11T04:00:00Z",
          impactOutcome: "NO_IMPACT",
          evidenceStatus: "VERIFIED",
          primaryReason: "WHITESPACE_ONLY_CHANGE",
        },
      ],
    });
    renderPage();
    const user = userEvent.setup();
    await user.click(await screen.findByText("55555555"));
    expect(await screen.findByText("Không phải drift")).toBeInTheDocument();
  });

  it("sends selected filters and drops empty ones", async () => {
    const list = vi.spyOn(intelligenceApi, "listDriftIssues").mockResolvedValue(page([issue()]));
    renderPage();
    const user = userEvent.setup();
    await screen.findByText("Issues (1)");

    await user.selectOptions(screen.getByLabelText("Severity"), "HIGH");
    await screen.findByText("Issues (1)");
    expect(list).toHaveBeenLastCalledWith(REPO_ID, { page: 0, size: 20, severity: "HIGH" });
  });

  it("does not call the API without DRIFT_READ", () => {
    permissions = ["WORKSPACE_VIEW"];
    const list = vi.spyOn(intelligenceApi, "listDriftIssues");
    renderPage();

    expect(screen.getByText("Không có quyền xem drift issues")).toBeInTheDocument();
    expect(list).not.toHaveBeenCalled();
  });

  it("shows an error state when the scope is denied (403)", async () => {
    vi.spyOn(intelligenceApi, "listDriftIssues").mockRejectedValue(
      new ApiProblemError({ status: 403, code: "ACCESS_DENIED", detail: "Scope denied" }),
    );
    renderPage();
    expect(await screen.findByText("Unable to load data")).toBeInTheDocument();
  });

  it("shows an error state for an unknown or cross-tenant issue (404)", async () => {
    vi.spyOn(intelligenceApi, "listDriftIssues").mockResolvedValue(page([issue()]));
    vi.spyOn(intelligenceApi, "getDriftIssue").mockRejectedValue(
      new ApiProblemError({ status: 404, code: "DRIFT_ISSUE_NOT_FOUND", detail: "Not found" }),
    );
    renderPage();
    const user = userEvent.setup();
    await user.click(await screen.findByText("55555555"));
    expect(await screen.findAllByText("Unable to load data")).not.toHaveLength(0);
  });

  it("supports ?issueId= deep link, Open Document link, and DOCUMENT_PUBLISHED_RESOLVED evidence", async () => {
    vi.spyOn(intelligenceApi, "listDriftIssues").mockResolvedValue(
      page([issue({ state: "RESOLVED" })]),
    );
    vi.spyOn(intelligenceApi, "getDriftIssue").mockResolvedValue(issue({ state: "RESOLVED" }));
    vi.spyOn(intelligenceApi, "getDriftIssueEvidence").mockResolvedValue({
      driftIssueId: ISSUE_ID,
      items: [
        {
          findingId: "77777777-7777-4777-8777-777777777777",
          observationKind: "DOCUMENT_PUBLISHED_RESOLVED",
          evaluatedTargetSha: SHA,
          documentVersion: "4",
          documentBoundSha: SHA,
          observedAt: "2026-12-12T12:20:00Z",
          impactOutcome: "RESOLVED",
          evidenceStatus: "VERIFIED",
          primaryReason: "DOCUMENT_PUBLISHED",
        },
      ],
    });

    renderPage(
      `/workspaces/${WS_ID}/repositories/${REPO_ID}/drift-issues?issueId=${ISSUE_ID}`,
    );

    expect(await screen.findByText("Resolved on Publish")).toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Open Document" })).toHaveAttribute(
      "href",
      `/workspaces/${WS_ID}/documents?documentId=${encodeURIComponent(DOC_ID)}`,
    );
    expect(screen.getAllByText("Resolved").length).toBeGreaterThan(0);
  });
});
