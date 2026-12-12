import { type AxiosAdapter } from "axios";
import { afterEach, describe, expect, it } from "vitest";
import {
  createDraft,
  getDocumentSourceLinks,
  replaceDocumentSourceLinks,
} from "@/api/authoringApi";
import { apiClient } from "@/api/client/axiosInstance";
import { describeError } from "@/api/client/problem";
import {
  getRepositoryCommit,
  getRepositoryPullRequest,
  listRepositoryCommits,
  listRepositoryPullRequests,
} from "@/api/githubIntegrationApi";
import { clearSession, setAccessToken } from "@/auth/session";

const REPO_ID = "55555555-5555-4555-8555-555555555555";
const DOC_ID = "66666666-6666-4666-8666-666666666666";
const VER_ID = "77777777-7777-4777-8777-777777777777";
const SHA = "a".repeat(40);

describe("Source browser and source-link API clients", () => {
  const originalAdapter = apiClient.defaults.adapter;

  afterEach(() => {
    apiClient.defaults.adapter = originalAdapter;
    clearSession();
  });

  it("calls API-053, API-054, and API-055 with expected URLs and query parameters", async () => {
    setAccessToken("jwt-dev");
    const calls: Array<{ method?: string; url?: string; params?: Record<string, unknown> }> = [];

    const adapter: AxiosAdapter = async (config) => {
      calls.push({
        method: config.method,
        url: config.url,
        params: config.params as Record<string, unknown> | undefined,
      });

      if (config.url?.endsWith("/pull-requests")) {
        return {
          status: 200,
          statusText: "OK",
          headers: {},
          config,
          data: {
            code: "PULL_REQUESTS_LISTED",
            message: "ok",
            data: {
              repositoryConnectionId: REPO_ID,
              state: "open",
              page: 0,
              size: 15,
              hasMore: false,
              items: [],
            },
          },
        };
      }

      if (config.url?.endsWith("/pull-requests/42")) {
        return {
          status: 200,
          statusText: "OK",
          headers: {},
          config,
          data: {
            code: "PULL_REQUEST_READ",
            message: "ok",
            data: {
              repositoryConnectionId: REPO_ID,
              number: 42,
              title: "Refund v2",
              state: "OPEN",
              headRef: "refs/heads/feat/refunds",
              headSha: SHA,
              baseRef: "refs/heads/main",
              baseSha: "b".repeat(40),
              authorLogin: "alice",
              updatedAt: "2026-12-12T10:00:00Z",
              draft: false,
              additions: 10,
              deletions: 2,
              changedFiles: 1,
              filesTruncated: false,
              files: [],
            },
          },
        };
      }

      if (config.url?.endsWith("/commits") && config.params && "sha" in config.params) {
        return {
          status: 200,
          statusText: "OK",
          headers: {},
          config,
          data: {
            code: "COMMIT_READ",
            message: "ok",
            data: {
              repositoryConnectionId: REPO_ID,
              sha: SHA,
              shortSha: SHA.slice(0, 7),
              messageHeadline: "feat: refunds",
              authorName: "Alice",
              authorLogin: "alice",
              committedAt: "2026-12-12T10:00:00Z",
              parentShas: [],
              additions: 5,
              deletions: 1,
              totalFiles: 1,
              filesTruncated: false,
              files: [],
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
          code: "COMMITS_LISTED",
          message: "ok",
          data: {
            repositoryConnectionId: REPO_ID,
            ref: "refs/heads/main",
            page: 0,
            size: 15,
            hasMore: false,
            items: [],
          },
        },
      };
    };

    apiClient.defaults.adapter = adapter;

    await listRepositoryPullRequests(REPO_ID, { state: "open", page: 0, size: 15 });
    await getRepositoryPullRequest(REPO_ID, 42, true);
    await listRepositoryCommits(REPO_ID, { ref: "refs/heads/main", page: 0, size: 15 });
    await getRepositoryCommit(REPO_ID, SHA, true);

    expect(calls).toEqual([
      {
        method: "get",
        url: `/api/v1/repositories/${REPO_ID}/pull-requests`,
        params: { state: "open", page: 0, size: 15 },
      },
      {
        method: "get",
        url: `/api/v1/repositories/${REPO_ID}/pull-requests/42`,
        params: { includeFiles: true },
      },
      {
        method: "get",
        url: `/api/v1/repositories/${REPO_ID}/commits`,
        params: { ref: "refs/heads/main", page: 0, size: 15 },
      },
      {
        method: "get",
        url: `/api/v1/repositories/${REPO_ID}/commits`,
        params: { sha: SHA, includeFiles: true },
      },
    ]);
  });

  it("includes sourceLinks on API-105 only when provided and supports API-103/API-170", async () => {
    setAccessToken("jwt-dev");
    const bodies: Array<{ method?: string; url?: string; body?: unknown }> = [];

    apiClient.defaults.adapter = async (config) => {
      const parsedBody =
        typeof config.data === "string" ? JSON.parse(config.data) : config.data;
      bodies.push({ method: config.method, url: config.url, body: parsedBody });

      if (config.url?.endsWith("/versions")) {
        return {
          status: 201,
          statusText: "Created",
          headers: {},
          config,
          data: {
            code: "DOCUMENT_DRAFT_CREATED",
            message: "ok",
            data: {
              versionId: VER_ID,
              documentId: DOC_ID,
              versionNo: 1,
              state: "DRAFT",
              revision: 1,
              sourceSha: SHA,
              createdAt: "2026-12-12T10:00:00Z",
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
          code: "DOCUMENT_SOURCE_LINKS_UPDATED",
          message: "ok",
          data: [
            {
              id: "link-1",
              documentId: DOC_ID,
              documentVersionId: VER_ID,
              sourcePath: "src/RefundController.java",
              symbol: "createRefund",
              sectionRef: null,
            },
          ],
        },
      };
    };

    await createDraft(
      DOC_ID,
      {
        content: "# Guide",
        targetKind: "TRACKED_BRANCH",
        targetRef: "refs/heads/main",
        sourceRelationship: "CODE_RELATED",
      },
      "idem-1",
    );

    await createDraft(
      DOC_ID,
      {
        content: "# Guide v2",
        targetKind: "TRACKED_BRANCH",
        targetRef: "refs/heads/main",
        explicitSha: SHA,
        sourceRelationship: "CODE_RELATED",
        sourceLinks: [{ sourcePath: "src/RefundController.java", symbol: "createRefund" }],
      },
      "idem-2",
    );

    const listed = await getDocumentSourceLinks(DOC_ID);
    const replaced = await replaceDocumentSourceLinks(DOC_ID, {
      documentVersionId: VER_ID,
      completeness: "COMPLETE",
      links: [
        {
          documentVersionId: VER_ID,
          sourcePath: "src/RefundController.java",
          symbol: "createRefund",
          sectionRef: null,
        },
      ],
    });

    expect(listed).toHaveLength(1);
    expect(replaced[0].sourcePath).toBe("src/RefundController.java");
    expect((bodies[0].body as Record<string, unknown>).sourceLinks).toBeUndefined();
    expect((bodies[1].body as Record<string, unknown>).sourceLinks).toEqual([
      { sourcePath: "src/RefundController.java", symbol: "createRefund" },
    ]);
    expect(bodies[3].method).toBe("put");
    expect(bodies[3].url).toBe(`/api/v1/documents/${DOC_ID}/source-links`);
  });

  it("maps LIV-207/208 error codes to clear UI messages", () => {
    expect(describeError({ status: 422, code: "SOURCE_PATH_NOT_FOUND" })).toContain(
      "linked source file paths",
    );
    expect(describeError({ status: 404, code: "PULL_REQUEST_NOT_FOUND" })).toContain(
      "pull request",
    );
    expect(describeError({ status: 404, code: "COMMIT_NOT_FOUND" })).toContain("commit");
    expect(describeError({ status: 409, code: "SOURCE_MAPPING_STATE_INVALID" })).toContain(
      "Draft status",
    );
  });
});
