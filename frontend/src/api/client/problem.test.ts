import { AxiosError, AxiosHeaders, type AxiosResponse } from "axios";
import { describe, expect, it } from "vitest";
import { ApiProblemError, describeError, toApiProblem } from "@/api/client/problem";

function makeAxiosError(
  status: number,
  data: unknown,
  headers: Record<string, string> = {},
): AxiosError {
  const response: AxiosResponse = {
    status,
    statusText: "Error",
    data,
    headers,
    config: { headers: new AxiosHeaders() },
  };
  return new AxiosError("Request failed", "ERR_BAD_REQUEST", response.config, undefined, response);
}

describe("problem normalization and error messaging", () => {
  it("parses RFC 9457 application/problem+json payloads", () => {
    const err = makeAxiosError(403, {
      status: 403,
      code: "SELF_VERIFICATION_DENIED",
      title: "Forbidden",
      detail: "Requester cannot verify own grant",
      correlationId: "corr-123",
    });

    const problem = toApiProblem(err);
    expect(problem).toBeInstanceOf(ApiProblemError);
    expect(problem.status).toBe(403);
    expect(problem.code).toBe("SELF_VERIFICATION_DENIED");
    expect(problem.correlationId).toBe("corr-123");
    expect(describeError(problem)).toBe(
      "You cannot verify your own repository access request. Ask another owner.",
    );
  });

  it("falls back safely when Gateway returns 401 without an RFC 9457 JSON body", () => {
    const err = makeAxiosError(401, "");
    const problem = toApiProblem(err);
    expect(problem.status).toBe(401);
    expect(problem.code).toBe("UNAUTHORIZED");
    expect(describeError(problem)).toBe("Your session has expired. Sign in again to continue.");
  });

  it("maps S01 and S04 codes cleanly without exposing raw enum keys", () => {
    const cases: Array<[number, string, string]> = [
      [409, "REVISION_CONFLICT", "This item changed while you were editing. Refresh and try again."],
      [403, "REVIEW_FORBIDDEN", "You do not have reviewer permissions in this workspace."],
      [403, "APPROVAL_FORBIDDEN", "You do not have final approval permissions in this workspace."],
      [503, "AUTHORIZATION_UNAVAILABLE", "Access verification is temporarily unavailable. Please try again shortly."],
      [503, "LOGIN_SECURITY_UNAVAILABLE", "Sign in is temporarily unavailable. Please try again shortly."],
    ];

    for (const [status, code, expected] of cases) {
      const msg = describeError(new ApiProblemError({ status, code }));
      expect(msg).toBe(expected);
      expect(msg).not.toContain(code);
    }
  });

  it("includes retry seconds on 429 RATE_LIMITED responses", () => {
    const err = makeAxiosError(429, { status: 429, code: "RATE_LIMITED" }, { "retry-after": "30" });
    const problem = toApiProblem(err);
    expect(problem.retryAfterSeconds).toBe(30);
    expect(describeError(problem)).toBe("Too many attempts. Please wait 30s and try again.");
  });
});
