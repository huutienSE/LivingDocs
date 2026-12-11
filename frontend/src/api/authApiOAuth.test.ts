import { afterEach, describe, expect, it, vi } from "vitest";
import { completeOAuthLogin, startGitHubOAuth, startGoogleOAuth } from "./authApi";
import { requestEnvelope } from "./client/envelope";

vi.mock("./client/envelope", () => ({ requestEnvelope: vi.fn() }));

describe("GitHub OAuth API transport", () => {
  afterEach(() => {
    vi.clearAllMocks(); document.cookie = "ld_oauth_csrf=; Max-Age=0; Path=/";
  });
  it("calls start anonymously with browser credentials", async () => {
    vi.mocked(requestEnvelope).mockResolvedValue({ data: { authorizationUrl: "https://github.com/login/oauth/authorize", expiresIn: 600 }, code: "OAUTH_STARTED", message: "", etag: null, status: 200 });
    await startGitHubOAuth();
    expect(requestEnvelope).toHaveBeenCalledWith({ method: "GET", url: "/api/v1/auth/github/start", skipAuth: true, withCredentials: true });
  });
  it("sends context CSRF header and cookies without putting them in the URL", async () => {
    document.cookie = "ld_oauth_csrf=context-csrf; Path=/";
    vi.mocked(requestEnvelope).mockResolvedValue({ data: { accessToken: "fixture-jwt", tokenType: "Bearer", expiresIn: 900 }, code: "LOGIN_SUCCEEDED", message: "", etag: null, status: 200 });
    await completeOAuthLogin();
    expect(requestEnvelope).toHaveBeenCalledWith({ method: "POST", url: "/api/v1/auth/oauth/complete", skipAuth: true, withCredentials: true, headers: { "X-OAuth-CSRF": "context-csrf" } });
  });
  it("starts Google anonymously with browser binding", async () => {
    vi.mocked(requestEnvelope).mockResolvedValue({ data: { authorizationUrl: "https://accounts.google.com/o/oauth2/v2/auth", expiresIn: 600 }, code: "OAUTH_STARTED", message: "", etag: null, status: 200 });
    await startGoogleOAuth();
    expect(requestEnvelope).toHaveBeenCalledWith({ method: "GET", url: "/api/v1/auth/google/start", skipAuth: true, withCredentials: true });
  });
  it("fails before sending when context CSRF cookie is missing", async () => {
    await expect(completeOAuthLogin()).rejects.toMatchObject({ code: "OAUTH_REQUEST_INVALID" });
    expect(requestEnvelope).not.toHaveBeenCalled();
  });
  it.each([
    { code: "OAUTH_REAUTHENTICATED", data: { proof: "not-a-login-token" } },
    { code: "LOGIN_SUCCEEDED", data: { accessToken: "", tokenType: "Bearer", expiresIn: 900 } },
  ])("rejects non-login or malformed completion data", async value => {
    document.cookie = "ld_oauth_csrf=context-csrf; Path=/";
    vi.mocked(requestEnvelope).mockResolvedValue({ ...value, message: "", etag: null, status: 200 });
    await expect(completeOAuthLogin()).rejects.toMatchObject({ code: "OAUTH_RESPONSE_INVALID" });
  });

});
