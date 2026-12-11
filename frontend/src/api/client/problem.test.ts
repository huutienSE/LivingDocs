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
      [409, "PROVISIONING_REQUEST_ALREADY_DECIDED", "This request was already decided. Review its latest status."],
      [409, "PROVISIONING_REQUEST_VERSION_CONFLICT", "This request changed. Review the latest details before confirming your decision again."],
      [409, "PROVISIONING_REQUESTER_INELIGIBLE", "The requester is no longer eligible for approval. You can still reject the pending request."],
      [403, "PLATFORM_PROVISIONING_PERMISSION_REQUIRED", "You no longer have permission to perform this action on organization requests."],
      [403, "REVIEW_FORBIDDEN", "You do not have reviewer permissions in this workspace."],
      [403, "APPROVAL_FORBIDDEN", "You do not have final approval permissions in this workspace."],
      [503, "AUTHORIZATION_UNAVAILABLE", "Access verification is temporarily unavailable. Please try again shortly."],
      [503, "LOGIN_SECURITY_UNAVAILABLE", "Sign in is temporarily unavailable. Please try again shortly."],
      [403, "TENANT_MEMBERSHIP_REQUIRED", "Your account is not an active member of this organization."],
      [412, "ROLE_SET_CHANGED", "Roles for this member were updated elsewhere. Reload the latest roles and try again."],
      [409, "ADMIN_CONFLICT", "This change conflicts with the current organization or membership state. Refresh and try again."],
      [409, "GRANT_CONFLICT", "This repository access request conflicts with the current grant or repository status."],
      [503, "BINDING_UNAVAILABLE", "Repository verification service is temporarily unavailable. Please try again shortly."],
      [503, "AUTHORITY_UNAVAILABLE", "Access service is temporarily unavailable. Please try again shortly."],
    ];

    for (const [status, code, expected] of cases) {
      const msg = describeError(new ApiProblemError({ status, code }));
      expect(msg).toBe(expected);
      expect(msg).not.toContain(code);
    }
  });

  it("translates GRANT_CONFLICT detail variants into plain product English", () => {
    expect(
      describeError(
        new ApiProblemError({
          status: 409,
          code: "GRANT_CONFLICT",
          detail: "Active grant already exists",
        }),
      ),
    ).toBe("An active repository access request already exists for this member and repository.");

    expect(
      describeError(
        new ApiProblemError({
          status: 409,
          code: "GRANT_CONFLICT",
          detail: "Repository binding is not active",
        }),
      ),
    ).toBe("This repository connection is not active yet and cannot be verified.");
  });

  it("includes retry seconds on 429 RATE_LIMITED responses", () => {
    const err = makeAxiosError(429, { status: 429, code: "RATE_LIMITED" }, { "retry-after": "30" });
    const problem = toApiProblem(err);
    expect(problem.retryAfterSeconds).toBe(30);
    expect(describeError(problem)).toBe("Too many attempts. Please wait 30s and try again.");
  });

  it("maps S02 GitHub integration and SELF_APPROVAL_FORBIDDEN codes without leaking internal terms", () => {
    const codes = [
      "SELF_APPROVAL_FORBIDDEN",
      "UNAUTHENTICATED",
      "USER_TOKEN_TRUST_UNAVAILABLE",
      "WORKSPACE_NOT_FOUND",
      "AUTHORIZATION_CONTEXT_NOT_FOUND",
      "AUTHORIZATION_CONTEXT_EXPIRED",
      "AUTHORIZATION_CONTEXT_CONSUMED",
      "AUTHORIZATION_CONTEXT_NOT_READY",
      "AUTHORIZATION_CONFIGURATION_CHANGED",
      "AUTHORIZATION_CONTEXT_LIMIT_REACHED",
      "OAUTH_STATE_INVALID",
      "GITHUB_REAUTHORIZATION_REQUIRED",
      "GITHUB_ACCESS_DENIED",
      "GITHUB_INSUFFICIENT_PERMISSIONS",
      "INSTALLATION_SELECTION_CHANGED",
      "REPOSITORY_SELECTION_CHANGED",
      "GITHUB_INSTALLATION_SUSPENDED",
      "REPOSITORY_IDENTITY_MISMATCH",
      "REPOSITORY_CONNECTION_CONFLICT",
      "GITHUB_AUTHORIZATION_UNAVAILABLE",
      "AUTHORIZATION_CONTEXT_UNAVAILABLE",
      "GITHUB_AUTHORIZATION_CONFIG_UNAVAILABLE",
      "AUTHORIZATION_SERVICE_UNAVAILABLE",
      "GITHUB_VERIFICATION_UNAVAILABLE",
      "REPOSITORY_PERSISTENCE_UNAVAILABLE",
      "PAYLOAD_TOO_LARGE",
    ];

    for (const code of codes) {
      const msg = describeError(new ApiProblemError({ status: 400, code }));
      expect(msg.length).toBeGreaterThan(10);
      expect(msg).not.toContain(code);
      expect(msg).not.toMatch(/\b(S01|S02|S04|API-047|ETag|Idempotency-Key)\b/);
    }
  });
});
