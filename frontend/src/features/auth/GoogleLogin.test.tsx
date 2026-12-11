import * as React from "react";
import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import { ApiProblemError } from "@/api/client/problem";
import { AppProviders } from "@/app/App";
import { clearSession, getAccessToken } from "@/auth/session";
import { LoginPage } from "./LoginPage";
import { OAuthCompletePage } from "./OAuthCompletePage";
import * as google from "./googleLogin";
import * as oauth from "./githubLogin";

function show(path: string) {
  window.history.replaceState({}, "", path);
  return render(<React.StrictMode><AppProviders><MemoryRouter initialEntries={[path]}><Routes>
    <Route path="/login" element={<LoginPage />} />
    <Route path="/auth/oauth/complete" element={<OAuthCompletePage />} />
    <Route path="/account/requests" element={<p>Google onboarding</p>} />
    <Route path="/admin" element={<p>Google tenant home</p>} />
    <Route path="/platform/overview" element={<p>Google platform home</p>} />
  </Routes></MemoryRouter></AppProviders></React.StrictMode>);
}

describe("LIV-141 Google login", () => {
  beforeEach(() => {
    vi.stubEnv("VITE_GITHUB_LOGIN_ENABLED", "false");
    vi.stubEnv("VITE_GOOGLE_LOGIN_ENABLED", "true");
    clearSession(); document.cookie = "ld_csrf=; Max-Age=0; Path=/";
  });
  afterEach(() => {
    clearSession(); vi.restoreAllMocks(); vi.unstubAllEnvs();
    vi.unstubAllGlobals();
    window.history.replaceState({}, "", "/");
  });

  it("completes Google-only login once in StrictMode and keeps JWT only in memory", async () => {
    const jwt = "google-memory-only-jwt";
    const localWrite = vi.fn();
    const sessionWrite = vi.fn();
    // Supply Web Storage explicitly: some Node/jsdom combinations expose neither storage.
    for (const [name, setItem] of [["localStorage", localWrite], ["sessionStorage", sessionWrite]] as const) {
      vi.stubGlobal(name, { setItem, getItem: () => null, removeItem: vi.fn(), clear: vi.fn(), key: () => null, length: 0 });
    }
    const complete = vi.spyOn(authApi, "completeOAuthLogin").mockResolvedValue({ accessToken: jwt, tokenType: "Bearer", expiresIn: 900 });
    vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue({ identityId: "google-user", tenantId: null, authzRevision: 0, evaluatedAt: "2026-12-11T00:00:00Z", tenantRoles: [], tenantPermissions: [], workspaceGrants: [] });
    show("/auth/oauth/complete");
    expect(await screen.findByText("Google onboarding")).toBeInTheDocument();
    expect(complete).toHaveBeenCalledTimes(1);
    expect(getAccessToken()).toBe(jwt);
    expect(localWrite.mock.calls.flat()).not.toContain(jwt);
    expect(sessionWrite.mock.calls.flat()).not.toContain(jwt);
    expect(window.location.href).not.toContain(jwt);
  });

  it("offers Google independently and recovers password login on a safe start error", async () => {
    const start = vi.spyOn(oauth, "beginOAuthLogin").mockRejectedValue(new Error("sensitive-provider-detail"));
    show("/login");
    expect(screen.queryByRole("button", { name: "Continue with GitHub" })).not.toBeInTheDocument();
    await userEvent.setup().click(screen.getByRole("button", { name: "Continue with Google" }));
    expect(await screen.findByText(/Unable to complete sign-in/)).toBeInTheDocument();
    expect(start).toHaveBeenCalledTimes(1);
    expect(screen.getByRole("button", { name: "Sign in" })).toBeEnabled();
    expect(screen.queryByText(/sensitive-provider-detail/)).not.toBeInTheDocument();
  });

  it.each([
    { name: "tenant owner", tenantId: "tenant-141", tenantRoles: ["TENANT_OWNER"], platformAuthority: null, landing: "Google tenant home" },
    { name: "platform administrator", tenantId: null, tenantRoles: [], platformAuthority: { roles: ["PLATFORM_ADMIN"], permissions: ["PLATFORM_OVERVIEW_READ"], authzRevision: 1 }, landing: "Google platform home" },
  ])("uses the refreshed access context to route a $name", async ({ tenantId, tenantRoles, platformAuthority, landing }) => {
    const complete = vi.spyOn(authApi, "completeOAuthLogin").mockResolvedValue({ accessToken: "test-google-jwt", tokenType: "Bearer", expiresIn: 900 });
    vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue({ identityId: "google-user", tenantId, tenantRoles, platformAuthority, authzRevision: 1, evaluatedAt: "2026-12-11T00:00:00Z", tenantPermissions: [], workspaceGrants: [] });
    show("/auth/oauth/complete");
    expect(await screen.findByText(landing)).toBeInTheDocument();
    expect(complete).toHaveBeenCalledTimes(1);
  });

  it.each(["OAUTH_CONSENT_DENIED", "OAUTH_ACCOUNT_CONFLICT", "OAUTH_EMAIL_UNVERIFIED", "OAUTH_REQUEST_INVALID", "OAUTH_PROVIDER_UNAVAILABLE"])("fails closed for %s in Google-only mode", async code => {
    const complete = vi.spyOn(authApi, "completeOAuthLogin").mockRejectedValue(new ApiProblemError({ status: 400, code }));
    const access = vi.spyOn(authApi, "fetchAccessContext");
    show("/auth/oauth/complete");
    expect(await screen.findByRole("link", { name: "Back to sign in" })).toHaveAttribute("href", "/login");
    expect(complete).toHaveBeenCalledTimes(1);
    expect(access).not.toHaveBeenCalled();
    expect(getAccessToken()).toBeNull();
  });

  it("disables both provider buttons and password submit while redirect is pending", async () => {
    vi.stubEnv("VITE_GITHUB_LOGIN_ENABLED", "true");
    vi.spyOn(oauth, "beginOAuthLogin").mockImplementation(() => new Promise(() => {}));
    show("/login");
    await userEvent.setup().click(screen.getByRole("button", { name: "Continue with Google" }));
    expect(screen.getByRole("button", { name: "Redirecting to Google..." })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Continue with GitHub" })).toBeDisabled();
    expect(screen.getByRole("button", { name: "Sign in" })).toBeDisabled();
  });

  it("redirects only to the exact Google authorization endpoint", async () => {
    const url = "https://accounts.google.com/o/oauth2/v2/auth?client_id=fixture&state=random";
    vi.spyOn(authApi, "startGoogleOAuth").mockResolvedValue({ authorizationUrl: url, expiresIn: 600 });
    const navigate = vi.fn(); await google.beginGoogleLogin(navigate);
    expect(navigate).toHaveBeenCalledWith(url);
  });

  it.each(["http://accounts.google.com/o/oauth2/v2/auth", "https://accounts.google.com.evil.test/o/oauth2/v2/auth", "https://accounts.google.com/other", "https://user@accounts.google.com/o/oauth2/v2/auth", "https://accounts.google.com/o/oauth2/v2/auth#token", "javascript:alert(1)"])("rejects unsafe URL %s", async authorizationUrl => {
    vi.spyOn(authApi, "startGoogleOAuth").mockResolvedValue({ authorizationUrl, expiresIn: 600 });
    const navigate = vi.fn();
    await expect(google.beginGoogleLogin(navigate)).rejects.toBeInstanceOf(ApiProblemError);
    expect(navigate).not.toHaveBeenCalled();
  });
});
