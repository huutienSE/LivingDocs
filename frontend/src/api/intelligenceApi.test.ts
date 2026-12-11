import { type AxiosAdapter, type InternalAxiosRequestConfig } from "axios";
import { afterEach, describe, expect, it } from "vitest";
import { apiClient } from "@/api/client/axiosInstance";
import { ApiProblemError } from "@/api/client/problem";
import {
  getDriftIssue,
  getDriftIssueEvidence,
  listDriftIssues,
  getAnalysisJob,
  getAnalysisJobEvidence,
  listAnalysisJobs,
} from "@/api/intelligenceApi";
import { clearSession, setAccessToken } from "@/auth/session";

const JOB_ID = "11111111-1111-4111-8111-111111111111";
const REPO_ID = "22222222-2222-4222-8222-222222222222";

function mockAdapter(
  handler: (config: InternalAxiosRequestConfig) => { status: number; data: unknown },
): AxiosAdapter {
  return async (config) => {
    const { status, data } = handler(config);
    const response = { data, status, statusText: String(status), headers: {}, config };
    if (status >= 400) {
      throw Object.assign(new Error(`HTTP ${status}`), { isAxiosError: true, response, config });
    }
    return response;
  };
}

describe("S03 intelligence API client (API-078/079/081/082/083/085)", () => {
  const originalAdapter = apiClient.defaults.adapter;

  afterEach(() => {
    apiClient.defaults.adapter = originalAdapter;
    clearSession();
  });

  it("unwraps the SuccessResponse envelope and calls the contract paths", async () => {
    setAccessToken("jwt-dev");
    const calls: Array<{ method?: string; url?: string; params?: Record<string, unknown> }> = [];
    apiClient.defaults.adapter = mockAdapter((config) => {
      calls.push({ method: config.method, url: config.url, params: config.params });
      if (config.url?.endsWith("/evidence")) {
        return {
          status: 200,
          data: { code: "OK", message: "ok", data: { jobId: JOB_ID, overallOutcome: "NO_IMPACT", evidenceStatus: "VERIFIED", items: [] } },
        };
      }
      if (config.url?.includes("/repositories/")) {
        return {
          status: 200,
          data: { code: "OK", message: "ok", data: { items: [], page: 0, size: 20, totalElements: 0 } },
        };
      }
      return { status: 200, data: { code: "OK", message: "ok", data: { jobId: JOB_ID, status: "CLAIMED" } } };
    });

    const job = await getAnalysisJob(JOB_ID);
    const page = await listAnalysisJobs(REPO_ID, { page: 1, size: 10, status: "FAILED" });
    const evidence = await getAnalysisJobEvidence(JOB_ID);

    expect(job.jobId).toBe(JOB_ID);
    expect(page.totalElements).toBe(0);
    expect(evidence.overallOutcome).toBe("NO_IMPACT");
    expect(calls).toEqual([
      { method: "get", url: `/api/v1/analysis-jobs/${JOB_ID}`, params: undefined },
      {
        method: "get",
        url: `/api/v1/repositories/${REPO_ID}/analysis-jobs`,
        params: { page: 1, size: 10, status: "FAILED" },
      },
      { method: "get", url: `/api/v1/analysis-jobs/${JOB_ID}/evidence`, params: undefined },
    ]);
  });

  it("omits unset list params and surfaces 404 problem responses", async () => {
    setAccessToken("jwt-dev");
    let seenParams: Record<string, unknown> | undefined;
    apiClient.defaults.adapter = mockAdapter((config) => {
      if (config.url?.includes("/repositories/")) {
        seenParams = config.params;
        return { status: 200, data: { code: "OK", message: "ok", data: { items: [], page: 0, size: 20, totalElements: 0 } } };
      }
      return {
        status: 404,
        data: { type: "about:blank", title: "Not found", status: 404, detail: "x", code: "ANALYSIS_JOB_NOT_FOUND", correlationId: "c" },
      };
    });

    await listAnalysisJobs(REPO_ID);
    expect(seenParams).toEqual({});
    await expect(getAnalysisJob(JOB_ID)).rejects.toMatchObject({
      constructor: ApiProblemError,
      status: 404,
    });
  });

  it("calls the drift issue contract paths and drops empty filters (API-082/083/085)", async () => {
    setAccessToken("jwt-dev");
    const calls: Array<{ url?: string; params?: Record<string, unknown> }> = [];
    apiClient.defaults.adapter = mockAdapter((config) => {
      calls.push({ url: config.url, params: config.params });
      if (config.url?.endsWith("/evidence")) {
        return { status: 200, data: { code: "OK", message: "ok", data: { driftIssueId: "i", items: [] } } };
      }
      if (config.url?.includes("/repositories/")) {
        return { status: 200, data: { code: "OK", message: "ok", data: { items: [], page: 0, size: 20, totalElements: 0 } } };
      }
      return { status: 200, data: { code: "OK", message: "ok", data: { driftIssueId: "i" } } };
    });

    await listDriftIssues(REPO_ID, { page: 0, size: 20, state: "DETECTED", severity: undefined });
    await getDriftIssue("i");
    await getDriftIssueEvidence("i");

    expect(calls).toEqual([
      { url: `/api/v1/repositories/${REPO_ID}/drift-issues`, params: { page: 0, size: 20, state: "DETECTED" } },
      { url: "/api/v1/drift-issues/i", params: undefined },
      { url: "/api/v1/drift-issues/i/evidence", params: undefined },
    ]);
  });
});
