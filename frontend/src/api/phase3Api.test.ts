import { AxiosHeaders, type AxiosAdapter, type InternalAxiosRequestConfig } from "axios";
import { afterEach, describe, expect, it } from "vitest";
import {
  createDocument,
  createDraft,
  getDocumentVersion,
  patchDraftContent,
  submitForReview,
} from "@/api/authoringApi";
import { apiClient } from "@/api/client/axiosInstance";
import { describeError } from "@/api/client/problem";
import {
  applyStaffMinorEdit,
  listReviewQueue,
  recordStaffDecision,
} from "@/api/reviewApi";
import { clearSession, setAccessToken } from "@/auth/session";

function readHeader(config: InternalAxiosRequestConfig, name: string): string | undefined {
  const headers = AxiosHeaders.from(config.headers);
  const val = headers.get(name);
  return typeof val === "string" ? val : undefined;
}

describe("Phase 3 S04 API clients & error mapping", () => {
  const originalAdapter = apiClient.defaults.adapter;

  afterEach(() => {
    apiClient.defaults.adapter = originalAdapter;
    clearSession();
  });

  it("sends Idempotency-Key and strong If-Match ETag across authoringApi mutations", async () => {
    setAccessToken("jwt-author");
    const calls: Array<{
      method?: string;
      url?: string;
      ifMatch?: string;
      idempotencyKey?: string;
    }> = [];

    const adapter: AxiosAdapter = async (config) => {
      calls.push({
        method: config.method,
        url: config.url,
        ifMatch: readHeader(config, "If-Match"),
        idempotencyKey: readHeader(config, "Idempotency-Key"),
      });

      if (config.url?.endsWith("/documents")) {
        return {
          status: 201,
          statusText: "Created",
          headers: {},
          config,
          data: {
            code: "DOCUMENT_CREATED",
            message: "ok",
            data: {
              documentId: "doc-1",
              workspaceId: "ws-1",
              collectionId: "col-1",
              repositoryConnectionId: "repo-1",
              title: "Architecture Guide",
              ownershipRef: "owner-1",
              status: "ACTIVE",
            },
          },
        };
      }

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
              versionId: "ver-1",
              documentId: "doc-1",
              versionNo: 1,
              state: "DRAFT",
              revision: 1,
              sourceSha: "a".repeat(40),
              createdAt: "2026-12-05T03:00:00Z",
            },
          },
        };
      }

      if (config.url?.endsWith("/content")) {
        return {
          status: 200,
          statusText: "OK",
          headers: { etag: '"ver-1:2"' },
          config,
          data: {
            code: "DOCUMENT_DRAFT_CONTENT_UPDATED",
            message: "ok",
            data: {
              documentId: "doc-1",
              versionId: "ver-1",
              state: "DRAFT",
              reviewStage: null,
              revision: 2,
              sourceBinding: null,
            },
          },
        };
      }

      if (config.url?.endsWith("/submit")) {
        return {
          status: 200,
          statusText: "OK",
          headers: { etag: '"ver-1:3"' },
          config,
          data: {
            code: "SUBMITTED",
            message: "ok",
            data: {
              documentId: "doc-1",
              versionId: "ver-1",
              state: "IN_REVIEW",
              reviewStage: "STAFF_REVIEW",
              revision: 3,
              sourceBinding: null,
            },
          },
        };
      }

      return {
        status: 200,
        statusText: "OK",
        headers: { etag: '"ver-1:1:hash"' },
        config,
        data: {
          code: "DOCUMENT_VERSION_LOADED",
          message: "ok",
          data: {
            versionId: "ver-1",
            documentId: "doc-1",
            versionNo: 1,
            state: "DRAFT",
            reviewStage: null,
            revision: 1,
            creatorActorRef: "actor-1",
            initiatedByIdentityId: "id-1",
            createdAt: "2026-12-05T03:00:00Z",
            templateVersionId: null,
            sourceSha: "a".repeat(40),
            sourceTargetKind: "TRACKED_BRANCH",
            sourceTargetRef: "refs/heads/main",
            sourceComparisonSha: null,
            sourceConfigRevision: null,
            sourceCapturedAt: null,
            content: "# Intro",
            contentFormat: "MARKDOWN",
            contentRef: null,
            contentRevisionNo: 1,
            editorIdentityId: "id-1",
            contentCreatedAt: "2026-12-05T03:00:00Z",
          },
        },
      };
    };
    apiClient.defaults.adapter = adapter;

    const doc = await createDocument("ws-1", {
      title: "Architecture Guide",
      collectionId: "col-1",
      repositoryConnectionId: "repo-1",
    });
    expect(doc.documentId).toBe("doc-1");

    await createDraft("doc-1", {
      content: "# Intro",
      targetKind: "TRACKED_BRANCH",
      targetRef: "refs/heads/main",
      sourceRelationship: "CODE_RELATED",
    });

    const loaded = await getDocumentVersion("ver-1");
    expect(loaded.etag).toBe('"ver-1:1:hash"');

    const patched = await patchDraftContent("ver-1", "# Intro Updated", loaded.etag ?? "");
    expect(patched.etag).toBe('"ver-1:2"');

    const submitted = await submitForReview("ver-1", patched.etag ?? "", "Ready for review");
    expect(submitted.data.state).toBe("IN_REVIEW");
    expect(submitted.etag).toBe('"ver-1:3"');

    expect(calls[0].idempotencyKey).toBeTruthy();
    expect(calls[1].idempotencyKey).toBeTruthy();
    expect(calls[3].ifMatch).toBe('"ver-1:1:hash"');
    expect(calls[4].ifMatch).toBe('"ver-1:2"');
    expect(calls[4].idempotencyKey).toBeTruthy();
  });

  it("handles queue queries, minor edits, and staff decisions with ETag + Idempotency-Key", async () => {
    setAccessToken("jwt-staff");
    const calls: Array<{
      url?: string;
      params?: Record<string, unknown>;
      ifMatch?: string;
      idempotencyKey?: string;
    }> = [];

    const adapter: AxiosAdapter = async (config) => {
      calls.push({
        url: config.url,
        params: config.params as Record<string, unknown> | undefined,
        ifMatch: readHeader(config, "If-Match"),
        idempotencyKey: readHeader(config, "Idempotency-Key"),
      });

      if (config.url?.endsWith("/review-queue")) {
        return {
          status: 200,
          statusText: "OK",
          headers: {},
          config,
          data: {
            code: "REVIEW_QUEUE_LOADED",
            message: "ok",
            data: { items: [], page: 0, size: 20, totalElements: 0 },
          },
        };
      }

      if (config.url?.endsWith("/staff-edits")) {
        return {
          status: 200,
          statusText: "OK",
          headers: { etag: '"ver-1:4"' },
          config,
          data: {
            code: "STAFF_MINOR_EDITED",
            message: "ok",
            data: {
              documentId: "doc-1",
              versionId: "ver-1",
              state: "IN_REVIEW",
              reviewStage: "STAFF_REVIEW",
              revision: 4,
              sourceBinding: null,
            },
          },
        };
      }

      return {
        status: 200,
        statusText: "OK",
        headers: { etag: '"ver-1:5"' },
        config,
        data: {
          code: "STAFF_REVIEW_PASSED",
          message: "ok",
          data: {
            documentId: "doc-1",
            versionId: "ver-1",
            state: "IN_REVIEW",
            reviewStage: "MANAGER_APPROVAL",
            revision: 5,
            sourceBinding: null,
          },
        },
      };
    };
    apiClient.defaults.adapter = adapter;

    await listReviewQueue({ page: 0, size: 20, workspaceId: "ws-1", driftSeverity: "HIGH" });
    expect(calls[0].params).toEqual({
      page: 0,
      size: 20,
      workspaceId: "ws-1",
      driftSeverity: "HIGH",
    });

    const edited = await applyStaffMinorEdit(
      "ver-1",
      {
        baseContentRevisionNo: 2,
        corrections: [
          {
            startOffset: 10,
            endOffset: 14,
            expectedText: "teh ",
            replacementText: "the ",
          },
        ],
        reason: "Fix typo",
      },
      '"ver-1:3:ctx"',
    );
    expect(edited.etag).toBe('"ver-1:4"');
    expect(calls[1].ifMatch).toBe('"ver-1:3:ctx"');

    const decided = await recordStaffDecision(
      "ver-1",
      { decision: "PASS", evidenceRefs: ["ev-1"] },
      edited.etag ?? "",
    );
    expect(decided.data.reviewStage).toBe("MANAGER_APPROVAL");
    expect(calls[2].ifMatch).toBe('"ver-1:4"');
    expect(calls[2].idempotencyKey).toBeTruthy();
  });

  it("translates S04 error codes into clean product English without raw enums", () => {
    const cases: Array<[number, string]> = [
      [403, "REVIEW_FORBIDDEN"],
      [403, "FORBIDDEN_SCOPE"],
      [403, "DOCUMENT_CREATION_FORBIDDEN"],
      [409, "STALE_SHA"],
      [409, "EDIT_BASE_CHANGED"],
      [409, "REPLAY_SNAPSHOT_UNAVAILABLE"],
      [400, "INVALID_IF_MATCH"],
      [412, "REVISION_CONFLICT"],
      [422, "RETURN_REASON_REQUIRED"],
      [422, "SUBMIT_EVIDENCE_REQUIRED"],
      [422, "EDIT_SCOPE_INVALID"],
      [428, "PRECONDITION_REQUIRED"],
      [500, "PERSISTENCE_ERROR"],
    ];

    for (const [status, code] of cases) {
      const msg = describeError({ status, code });
      expect(msg.length).toBeGreaterThan(10);
      expect(msg).not.toContain(code);
      expect(msg).not.toMatch(/ETag|S01|S04/);
    }
  });

  it("never exposes unmapped 400/500 backend detail strings mentioning internal terms", () => {
    const msg400 = describeError({
      status: 400,
      code: "UNMAPPED_BAD_REQUEST",
      detail: "Use the exact strong ETag returned for this version.",
    });
    expect(msg400).toBe("Please check your input and try again.");
    expect(msg400).not.toContain("ETag");

    const msg500 = describeError({
      status: 500,
      code: "UNMAPPED_SERVER_ERROR",
      detail: "S01 downstream SQL exception",
    });
    expect(msg500).toBe("Something went wrong on the server. Please try again.");
    expect(msg500).not.toContain("S01");
  });
});
