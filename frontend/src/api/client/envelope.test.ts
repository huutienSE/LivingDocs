import type { AxiosResponse } from "axios";
import { describe, expect, it } from "vitest";
import { unwrapEnvelopeResponse } from "@/api/client/envelope";
import { ApiProblemError } from "@/api/client/problem";

function makeResponse(
  status: number,
  data: unknown,
  headers: Record<string, string> = {},
): AxiosResponse<unknown> {
  return {
    status,
    statusText: "",
    data,
    headers,
    config: {} as AxiosResponse["config"],
  };
}

describe("unwrapEnvelopeResponse", () => {
  it("unwraps SuccessResponse<T> and captures strong ETag", () => {
    const res = makeResponse(
      200,
      {
        code: "ACCESS_CONTEXT_LOADED",
        message: "Access context loaded",
        data: { identityId: "id-1", tenantId: null },
      },
      { etag: '"ver-1:revision-2"' },
    );

    const envelope = unwrapEnvelopeResponse<{ identityId: string; tenantId: string | null }>(res);
    expect(envelope).toEqual({
      data: { identityId: "id-1", tenantId: null },
      code: "ACCESS_CONTEXT_LOADED",
      message: "Access context loaded",
      etag: '"ver-1:revision-2"',
      status: 200,
    });
  });

  it("handles 202 Accepted responses with data: null", () => {
    const res = makeResponse(202, {
      code: "TENANT_INVITATION_RECEIVED",
      message: "Invitation processed",
      data: null,
    });

    const envelope = unwrapEnvelopeResponse<null>(res);
    expect(envelope.status).toBe(202);
    expect(envelope.data).toBeNull();
    expect(envelope.code).toBe("TENANT_INVITATION_RECEIVED");
  });

  it("handles 204 No Content without throwing JSON format errors", () => {
    const res = makeResponse(204, "");
    const envelope = unwrapEnvelopeResponse<null>(res);
    expect(envelope).toEqual({
      data: null,
      code: "NO_CONTENT",
      message: "",
      etag: null,
      status: 204,
    });
  });

  it("throws ApiProblemError when response body does not match SuccessResponse<T>", () => {
    const res = makeResponse(200, { unexpected: true });
    expect(() => unwrapEnvelopeResponse(res)).toThrowError(ApiProblemError);
  });
});
