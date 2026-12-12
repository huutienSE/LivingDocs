import { AxiosHeaders, type AxiosAdapter, type InternalAxiosRequestConfig } from "axios";
import { afterEach, describe, expect, it } from "vitest";
import {
  getApprovalContext,
  listApprovalHistory,
  listApprovalQueue,
  publishDocumentVersion,
  recordManagerDecision,
} from "@/api/approvalApi";
import { revalidateDocumentVersion } from "@/api/authoringApi";
import { apiClient } from "@/api/client/axiosInstance";
import { ApiProblemError } from "@/api/client/problem";
import {
  cancelGitHubAuthorizationContext,
  connectWorkspaceRepository,
  getGitHubAuthorization,
  listAllWorkspaceRepositoryConnections,
  listGitHubInstallations,
  listGitHubRepositories,
  listWorkspaceRepositoryConnections,
  startGitHubAuthorizationContext,
} from "@/api/githubIntegrationApi";
import { isAuthzErrorRequiringRefresh } from "@/api/queryKeys";
import { clearSession, setAccessToken } from "@/auth/session";

function readHeader(config: InternalAxiosRequestConfig, name: string): string | undefined {
  const headers = AxiosHeaders.from(config.headers);
  const val = headers.get(name);
  return typeof val === "string" ? val : undefined;
}

describe("Phase 4 S04 Approval & S02 GitHub API clients", () => {
  const originalAdapter = apiClient.defaults.adapter;

  afterEach(() => {
    apiClient.defaults.adapter = originalAdapter;
    clearSession();
  });

  it("handles S04 API-122..125 approval queue, context ETag, manager decision, and history", async () => {
    setAccessToken("jwt-manager");
    const calls: Array<{
      method?: string;
      url?: string;
      params?: Record<string, unknown>;
      data?: unknown;
      ifMatch?: string;
      idempotencyKey?: string;
    }> = [];

    const adapter: AxiosAdapter = async (config) => {
      calls.push({
        method: config.method,
        url: config.url,
        params: config.params as Record<string, unknown> | undefined,
        data: typeof config.data === "string" ? JSON.parse(config.data) : config.data,
        ifMatch: readHeader(config, "If-Match"),
        idempotencyKey: readHeader(config, "Idempotency-Key"),
      });

      if (config.url === "/api/v1/approval-queue") {
        return {
          status: 200,
          statusText: "OK",
          headers: {},
          config,
          data: {
            code: "APPROVAL_QUEUE_LOADED",
            message: "ok",
            data: { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 },
          },
        };
      }

      if (config.url?.endsWith("/approval-context")) {
        return {
          status: 200,
          statusText: "OK",
          headers: { etag: '"ver-1:5"' },
          config,
          data: {
            code: "APPROVAL_CONTEXT_LOADED",
            message: "ok",
            data: {
              version: {
                documentId: "doc-1",
                versionId: "ver-1",
                state: "IN_REVIEW",
                reviewStage: "MANAGER_APPROVAL",
                revision: 5,
                sourceBinding: null,
              },
              documentTitle: "Architecture Guide",
              versionNo: 1,
              workspaceId: "ws-1",
              awaitingManagerDecision: true,
              currentContent: null,
              staffDecisions: [],
              approvalDecisions: [],
              evidence: [],
            },
          },
        };
      }

      if (config.url?.endsWith("/manager-decisions")) {
        return {
          status: 200,
          statusText: "OK",
          headers: { etag: '"ver-1:6"' },
          config,
          data: {
            code: "VERSION_FINAL_APPROVED",
            message: "ok",
            data: {
              documentId: "doc-1",
              versionId: "ver-1",
              state: "APPROVED",
              reviewStage: null,
              revision: 6,
              sourceBinding: null,
            },
          },
        };
      }

      return {
        status: 200,
        statusText: "OK",
        headers: {},
        config,
        data: {
          code: "APPROVAL_HISTORY_LOADED",
          message: "ok",
          data: {
            documentId: "doc-1",
            versionId: "ver-1",
            currentState: "APPROVED",
            currentReviewStage: null,
            currentRevision: 6,
            items: [],
            page: 0,
            size: 50,
            totalElements: 0,
            totalPages: 0,
          },
        },
      };
    };
    apiClient.defaults.adapter = adapter;

    await listApprovalQueue(0, 20);
    expect(calls[0].params).toEqual({ page: 0, size: 20 });

    const ctx = await getApprovalContext("ver-1");
    expect(ctx.etag).toBe('"ver-1:5"');

    const decided = await recordManagerDecision(
      "ver-1",
      {
        decision: "FINAL_APPROVE",
        reason: "  Verified ready  ",
        evidenceRefs: ["ev-1"],
      },
      ctx.etag ?? "",
      "idem-manager-1",
    );
    expect(decided.etag).toBe('"ver-1:6"');
    expect(decided.data.state).toBe("APPROVED");
    expect(calls[2].ifMatch).toBe('"ver-1:5"');
    expect(calls[2].idempotencyKey).toBe("idem-manager-1");
    expect(calls[2].data).toEqual({
      decision: "FINAL_APPROVE",
      reason: "Verified ready",
      evidenceRefs: ["ev-1"],
    });

    await listApprovalHistory("ver-1", 0, 50);
    expect(calls[3].params).toEqual({ page: 0, size: 50 });
  });

  it("handles S02 GitHub authorization, 1-based discovery, and 201 vs 200 repository connect", async () => {
    setAccessToken("jwt-lead");
    const calls: Array<{
      method?: string;
      url?: string;
      params?: Record<string, unknown>;
      data?: unknown;
      withCredentials?: boolean;
    }> = [];
    let connectStatus = 201;
    let connectCode = "REPOSITORY_CONNECTION_CREATED";

    const adapter: AxiosAdapter = async (config) => {
      calls.push({
        method: config.method,
        url: config.url,
        params: config.params as Record<string, unknown> | undefined,
        data: typeof config.data === "string" ? JSON.parse(config.data) : config.data,
        withCredentials: config.withCredentials,
      });

      if (config.url === "/api/v1/integrations/github/authorization-contexts" && config.method === "post") {
        return {
          status: 201,
          statusText: "Created",
          headers: {},
          config,
          data: {
            code: "GITHUB_AUTHORIZATION_CONTEXT_CREATED",
            message: "ok",
            data: {
              contextId: "ctx-1",
              expiresAt: "2026-12-09T10:00:00Z",
              authorizationUrl: "https://github.com/login/oauth/authorize",
              installationUrl: "https://github.com/apps/livingdocs/installations/new",
            },
          },
        };
      }

      if (config.url === "/api/v1/integrations/github/authorization") {
        return {
          status: 200,
          statusText: "OK",
          headers: {},
          config,
          data: {
            code: "GITHUB_AUTHORIZATION_CONTEXT_READ",
            message: "ok",
            data: {
              workspaceId: "ws-1",
              integrationType: "GITHUB_APP",
              app: {
                appId: "123",
                slug: "livingdocs",
                name: "LivingDocs App",
                installationUrl: "https://github.com/apps/livingdocs/installations/new",
              },
              requirementsRevision: "rev-1",
              requiredPermissions: [],
              requiredEvents: [],
              context: { status: "AUTHORIZED", contextId: "ctx-1" },
              verification: { status: "VERIFIED_SUFFICIENT" },
            },
          },
        };
      }

      if (config.url?.endsWith("/installations")) {
        return {
          status: 200,
          statusText: "OK",
          headers: {},
          config,
          data: {
            code: "GITHUB_INSTALLATIONS_LISTED",
            message: "ok",
            data: { items: [], page: 2, hasNext: false },
          },
        };
      }

      if (config.url?.endsWith("/repositories")) {
        return {
          status: 200,
          statusText: "OK",
          headers: {},
          config,
          data: {
            code: "GITHUB_REPOSITORIES_LISTED",
            message: "ok",
            data: { items: [], page: 3, hasNext: false },
          },
        };
      }

      if (config.method === "delete") {
        return {
          status: 204,
          statusText: "No Content",
          headers: {},
          config,
          data: "",
        };
      }

      return {
        status: connectStatus,
        statusText: connectStatus === 201 ? "Created" : "OK",
        headers: {},
        config,
        data: {
          code: connectCode,
          message: "ok",
          data: {
            repositoryConnectionId: "rc-1",
            workspaceId: "ws-1",
            githubConnectionId: "gc-1",
            externalRepoId: "999",
            repositoryFullName: "acme/docs",
            defaultBranch: "main",
            status: "ACTIVE",
            createdAt: "2026-12-09T09:00:00Z",
            updatedAt: "2026-12-09T09:00:00Z",
          },
        },
      };
    };
    apiClient.defaults.adapter = adapter;

    await startGitHubAuthorizationContext("ws-1");
    expect(calls[0].withCredentials).toBe(true);
    expect(calls[0].data).toEqual({ workspaceId: "ws-1" });

    await getGitHubAuthorization({ workspaceId: "ws-1", installationPage: 2 });
    expect(calls[1].params).toEqual({ workspaceId: "ws-1" });

    await getGitHubAuthorization({
      workspaceId: "ws-1",
      authorizationContextId: "ctx-1",
      installationId: "42",
      installationPage: 2,
    });
    expect(calls[2].params).toEqual({
      workspaceId: "ws-1",
      authorizationContextId: "ctx-1",
      installationId: "42",
      installationPage: 2,
    });

    await listGitHubInstallations("ctx-1", 2);
    expect(calls[3].params).toEqual({ page: 2 });

    await listGitHubRepositories("ctx-1", "42", 3);
    expect(calls[4].params).toEqual({ page: 3 });

    const created = await connectWorkspaceRepository("ws-1", {
      authorizationContextId: "ctx-1",
      installationId: "42",
      installationPage: 2,
      githubRepositoryId: "999",
      repositoryPage: 3,
    });
    expect(created.reused).toBe(false);

    connectStatus = 200;
    connectCode = "REPOSITORY_CONNECTION_REUSED";
    const reused = await connectWorkspaceRepository("ws-1", {
      authorizationContextId: "ctx-1",
      installationId: "42",
      installationPage: 2,
      githubRepositoryId: "999",
      repositoryPage: 3,
    });
    expect(reused.reused).toBe(true);

    await cancelGitHubAuthorizationContext("ctx-1");
    expect(calls[7].withCredentials).toBe(true);
    expect(calls[7].method).toBe("delete");
  });

  it("does not trigger AccessContext refresh on SELF_APPROVAL_FORBIDDEN", () => {
    expect(
      isAuthzErrorRequiringRefresh(
        new ApiProblemError({ status: 403, code: "SELF_APPROVAL_FORBIDDEN" }),
      ),
    ).toBe(false);
    expect(
      isAuthzErrorRequiringRefresh(
        new ApiProblemError({ status: 403, code: "APPROVAL_FORBIDDEN" }),
      ),
    ).toBe(true);
  });

  it("handles S02 API-048 workspace repository connections pagination", async () => {
    setAccessToken("jwt-member");
    const calls: Array<{ url?: string; params?: Record<string, unknown> }> = [];

    const firstPageItems = Array.from({ length: 100 }, (_, index) => ({
      repositoryConnectionId: `rc-${index}`,
      repositoryFullName: `acme/repo-${index}`,
      defaultBranch: "main",
      status: "ACTIVE",
    }));

    const adapter: AxiosAdapter = async (config) => {
      const params = config.params as Record<string, unknown> | undefined;
      calls.push({ url: config.url, params });
      const page = Number(params?.page ?? 0);
      const size = Number(params?.size ?? 20);

      if (size === 20) {
        return {
          status: 200,
          statusText: "OK",
          headers: {},
          config,
          data: {
            code: "REPOSITORY_CONNECTIONS_LISTED",
            message: "ok",
            data: {
              items: [firstPageItems[0]],
              page: 0,
              size: 20,
              totalElements: 1,
            },
          },
        };
      }

      return {
        status: 200,
        statusText: "OK",
        headers: {},
        config,
        data: {
          code: "REPOSITORY_CONNECTIONS_LISTED",
          message: "ok",
          data: {
            items:
              page === 0
                ? firstPageItems
                : [
                    {
                      repositoryConnectionId: "rc-100",
                      repositoryFullName: "acme/repo-100",
                      defaultBranch: "develop",
                      status: "ACTIVE",
                    },
                  ],
            page,
            size,
            totalElements: 101,
          },
        },
      };
    };
    apiClient.defaults.adapter = adapter;

    const singlePage = await listWorkspaceRepositoryConnections("ws-1", 0, 20);
    expect(calls[0].url).toBe("/api/v1/workspaces/ws-1/repository-connections");
    expect(calls[0].params).toEqual({ page: 0, size: 20 });
    expect(singlePage.totalElements).toBe(1);
    expect(singlePage.items[0].repositoryFullName).toBe("acme/repo-0");

    const all = await listAllWorkspaceRepositoryConnections("ws-1");
    expect(calls[1].params).toEqual({ page: 0, size: 100 });
    expect(calls[2].params).toEqual({ page: 1, size: 100 });
    expect(all).toHaveLength(101);
    expect(all[100].repositoryFullName).toBe("acme/repo-100");
  });

  it("sends strict {} body for API-127 publish and header-only If-Match for API-114 revalidation", async () => {
    setAccessToken("jwt-manager");
    const calls: Array<{
      method?: string;
      url?: string;
      data?: unknown;
      ifMatch?: string;
      idempotencyKey?: string;
    }> = [];

    const adapter: AxiosAdapter = async (config) => {
      calls.push({
        method: config.method,
        url: config.url,
        data: typeof config.data === "string" ? JSON.parse(config.data) : config.data,
        ifMatch: readHeader(config, "If-Match"),
        idempotencyKey: readHeader(config, "Idempotency-Key"),
      });

      if (config.url?.endsWith("/publish")) {
        return {
          status: 200,
          statusText: "OK",
          headers: { etag: '"ver-1:7"' },
          config,
          data: {
            code: "DOCUMENT_PUBLISHED",
            message: "ok",
            data: {
              documentId: "doc-1",
              versionId: "ver-1",
              state: "PUBLISHED",
              reviewStage: null,
              revision: 7,
              sourceBinding: null,
              publishedAt: "2026-12-12T12:00:00Z",
            },
          },
        };
      }

      return {
        status: 200,
        statusText: "OK",
        headers: { etag: '"ver-1:8"' },
        config,
        data: {
          code: "DOCUMENT_REVALIDATED",
          message: "Restored",
          data: {
            revalidationId: "rev-1",
            documentVersionId: "ver-1",
            priorStage: "APPROVED",
            resultingState: "APPROVED",
            resultingReviewStage: null,
            outcome: "NO_RELEVANT_IMPACT",
            evidenceStatus: "VERIFIED",
            evaluatedHeadSha: "a".repeat(40),
            revision: 8,
            checkedAt: "2026-12-12T12:05:00Z",
          },
        },
      };
    };
    apiClient.defaults.adapter = adapter;

    const published = await publishDocumentVersion("ver-1", '"ver-1:6"', "idem-pub-1");
    expect(published.data.state).toBe("PUBLISHED");
    expect(published.etag).toBe('"ver-1:7"');
    expect(calls[0]).toEqual({
      method: "post",
      url: "/api/v1/document-versions/ver-1/publish",
      data: {},
      ifMatch: '"ver-1:6"',
      idempotencyKey: "idem-pub-1",
    });

    const revalidated = await revalidateDocumentVersion("ver-1", '"ver-1:7"');
    expect(revalidated.code).toBe("DOCUMENT_REVALIDATED");
    expect(revalidated.etag).toBe('"ver-1:8"');
    expect(calls[1].url).toBe("/api/v1/document-versions/ver-1/revalidations");
    expect(calls[1].data).toBeUndefined();
    expect(calls[1].ifMatch).toBe('"ver-1:7"');
  });
});
