import * as React from "react";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, Route, Routes, Link } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import * as authApi from "@/api/authApi";
import { ApiProblemError } from "@/api/client/problem";
import { AppProviders } from "@/app/App";
import { useAuth } from "@/auth/AuthProvider";
import { clearSession, getAccessToken, setAccessToken } from "@/auth/session";
import { LoginPage } from "./LoginPage";
import { OAuthCompletePage } from "./OAuthCompletePage";
import * as github from "./githubLogin";

const context: authApi.AccessContext = {
  identityId: "github-identity", tenantId: null, authzRevision: 0,
  evaluatedAt: "2026-12-11T00:00:00Z", tenantRoles: [], tenantPermissions: [], workspaceGrants: [],
};
const login = { accessToken: "test-memory-only-jwt", tokenType: "Bearer", expiresIn: 900 };

function SessionProbe() {
  const auth = useAuth();
  return <div>{auth.status}:{auth.accessContext?.identityId}</div>;
}

function show(path: string, strict = false) {
  window.history.replaceState({}, "", path);
  const app = <AppProviders><MemoryRouter initialEntries={[path]}><Routes>
    <Route path="/login" element={<LoginPage />} />
    <Route path="/auth/oauth/complete" element={<OAuthCompletePage />} />
    <Route path="/account/requests" element={<SessionProbe />} />
    <Route path="/account/security" element={<div>Security Target</div>} />
  </Routes></MemoryRouter></AppProviders>;
  return render(strict ? <React.StrictMode>{app}</React.StrictMode> : app);
}

describe("LIV-140 GitHub login", () => {
  beforeEach(() => {
    vi.stubEnv("VITE_GITHUB_LOGIN_ENABLED", "true");
    vi.stubEnv("VITE_GOOGLE_LOGIN_ENABLED", "false");
    clearSession();
    document.cookie = "ld_csrf=; Max-Age=0; Path=/";
    document.cookie = "ld_oauth_csrf=; Max-Age=0; Path=/";
  });
  afterEach(() => {
    clearSession(); vi.restoreAllMocks(); vi.unstubAllEnvs();
    window.history.replaceState({}, "", "/");
  });

  it("installs JWT in memory, loads access context and routes an unassigned user to account requests", async () => {
    const completion = vi.spyOn(authApi, "completeOAuthLogin").mockResolvedValue(login);
    vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(context);
    show("/auth/oauth/complete", true);
    expect(await screen.findByText("authenticated:github-identity")).toBeInTheDocument();
    expect(completion).toHaveBeenCalledTimes(1);
    expect(getAccessToken()).toBe(login.accessToken);
    expect(JSON.stringify(window.localStorage) ?? "").not.toContain(login.accessToken);
    expect(JSON.stringify(window.sessionStorage) ?? "").not.toContain(login.accessToken);
    expect(window.location.href).not.toContain(login.accessToken);
  });

  it("does not restore an older browser session before OAuth completion", async () => {
    document.cookie = "ld_csrf=old-session-csrf; Path=/";
    const restore = vi.spyOn(authApi, "refreshBrowserSession").mockResolvedValue("old-token");
    vi.spyOn(authApi, "completeOAuthLogin").mockResolvedValue(login);
    vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(context);
    show("/auth/oauth/complete");
    expect(await screen.findByText("authenticated:github-identity")).toBeInTheDocument();
    expect(restore).not.toHaveBeenCalled();
  });

  it.each([
    ["OAUTH_CONSENT_DENIED", "Bạn đã hủy cấp quyền"],
    ["OAUTH_ACCOUNT_CONFLICT", "Email này đã có tài khoản"],
    ["OAUTH_EMAIL_UNVERIFIED", "email đã được xác minh"],
    ["OAUTH_PROVIDER_UNAVAILABLE", "Chưa thể xác minh"],
    ["OAUTH_REQUEST_INVALID", "Liên kết có thể đã hết hạn"],
    ["OAUTH_CONSENT_DENIED", "You cancelled sign-in"],
    ["OAUTH_ACCOUNT_CONFLICT", "An account with this email already exists"],
    ["OAUTH_EMAIL_UNVERIFIED", "verified primary email address"],
    ["OAUTH_PROVIDER_UNAVAILABLE", "Unable to verify your account"],
    ["OAUTH_REQUEST_INVALID", "may have expired"],
  ])("shows safe failure %s without retrying the one-time POST", async (code, message) => {
    const completion = vi.spyOn(authApi, "completeOAuthLogin").mockRejectedValue(new ApiProblemError({ status: 400, code }));
    const access = vi.spyOn(authApi, "fetchAccessContext");
    show("/auth/oauth/complete", true);
    expect(await screen.findByText(new RegExp(message))).toBeInTheDocument();
    expect(screen.getAllByRole("link", { name: "Back to sign in" })[0]).toHaveAttribute("href", "/login");
    expect(completion).toHaveBeenCalledTimes(1); expect(access).not.toHaveBeenCalled();
    expect(getAccessToken()).toBeNull();
  });

  it("does not install a token when session generation changes during completion", async () => {
    let resolve!: (result: authApi.LoginResult) => void;
    vi.spyOn(authApi, "completeOAuthLogin").mockImplementation(() => new Promise(done => { resolve = done; }));
    const access = vi.spyOn(authApi, "fetchAccessContext");
    show("/auth/oauth/complete");
    await waitFor(() => expect(resolve).toBeDefined());
    clearSession(); resolve(login);
    expect(await screen.findByText(/session changed while signing in/i)).toBeInTheDocument();
    expect(getAccessToken()).toBeNull(); expect(access).not.toHaveBeenCalled();
  });

  it("hides the entry and prevents completion when disabled", () => {
    vi.stubEnv("VITE_GITHUB_LOGIN_ENABLED", "false");
    const completion = vi.spyOn(authApi, "completeOAuthLogin");
    const view = show("/login");
    expect(screen.queryByRole("button", { name: "Continue with GitHub" })).not.toBeInTheDocument();
    view.unmount(); show("/auth/oauth/complete");
    expect(screen.getByText("Đăng nhập qua nhà cung cấp chưa được bật.")).toBeInTheDocument();
    expect(screen.getByText("GitHub sign-in is not enabled.")).toBeInTheDocument();
    expect(completion).not.toHaveBeenCalled();
  });

  it("starts GitHub from its button and keeps password login available after failure", async () => {
    const user = userEvent.setup();
    const start = vi.spyOn(github, "beginGitHubLogin").mockRejectedValue(new ApiProblemError({ status: 503, code: "OAUTH_PROVIDER_UNAVAILABLE" }));
    show("/login"); await user.click(screen.getByRole("button", { name: "Continue with GitHub" }));
    expect(await screen.findByText(/Unable to verify your account/)).toBeInTheDocument();
    expect(start).toHaveBeenCalledTimes(1);
    expect(screen.getByRole("button", { name: "Sign in" })).toBeEnabled();
  });

  it("uses authorizationUrl JSON and redirects only to the GitHub authorize endpoint", async () => {
    const url = "https://github.com/login/oauth/authorize?client_id=test&state=random";
    vi.spyOn(authApi, "startOAuthLogin").mockResolvedValue({ authorizationUrl: url, expiresIn: 600 });
    const navigate = vi.fn(); await github.beginGitHubLogin(navigate);
    expect(navigate).toHaveBeenCalledWith(url);
  });

  it.each(["https://evil.example/login/oauth/authorize", "http://github.com/login/oauth/authorize", "https://github.com/elsewhere", "https://user@github.com/login/oauth/authorize"]) (
    "rejects an unsafe authorization URL %s", async authorizationUrl => {
      vi.spyOn(authApi, "startOAuthLogin").mockResolvedValue({ authorizationUrl, expiresIn: 600 });
      const navigate = vi.fn(); await expect(github.beginGitHubLogin(navigate)).rejects.toBeInstanceOf(ApiProblemError);
      expect(navigate).not.toHaveBeenCalled();
    },
  );

  it.each(["OAUTH_LINKED", "OAUTH_REAUTHENTICATED"] as const)(
    "routes authenticated %s completion outcome back to Account Security",
    async (kind) => {
      document.cookie = "ld_csrf=active-csrf; Path=/";
      setAccessToken("active-jwt");
      vi.spyOn(authApi, "fetchAccessContext").mockResolvedValue(context);
      vi.spyOn(authApi, "completeOAuthFlow").mockResolvedValue({ kind });
      vi.stubGlobal("navigator", {
        locks: { request: (_name: string, run: () => Promise<unknown>) => run() },
      });

      const user = userEvent.setup();
      window.history.replaceState({}, "", "/account/requests");
      const view = render(
        <AppProviders>
          <MemoryRouter initialEntries={["/account/requests"]}>
            <Routes>
              <Route
                path="/account/requests"
                element={
                  <div>
                    <SessionProbe />
                    <Link to="/auth/oauth/complete">Complete Flow</Link>
                  </div>
                }
              />
              <Route path="/auth/oauth/complete" element={<OAuthCompletePage />} />
              <Route path="/account/security" element={<div>Security Target</div>} />
            </Routes>
          </MemoryRouter>
        </AppProviders>,
      );
      expect(await screen.findByText("authenticated:github-identity")).toBeInTheDocument();
      await user.click(screen.getByRole("link", { name: "Complete Flow" }));
      expect(await screen.findByText("Security Target")).toBeInTheDocument();
      view.unmount();
    },
  );
});
