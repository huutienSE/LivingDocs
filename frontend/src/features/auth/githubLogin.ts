import { startOAuthLogin, type OAuthProvider } from "@/api/authApi";
import { ApiProblemError, toApiProblem } from "@/api/client/problem";

export function githubLoginEnabled(): boolean {
  return import.meta.env.VITE_GITHUB_LOGIN_ENABLED === "true";
}

export function googleLoginEnabled(): boolean {
  return import.meta.env.VITE_GOOGLE_LOGIN_ENABLED === "true";
}

/** Validates provider authorize URL origin and path before navigating away from the app. */
export function validateOAuthAuthorizeUrl(provider: OAuthProvider, rawUrl: string): string {
  const target = new URL(rawUrl);
  const expectedOrigin = provider === "github" ? "https://github.com" : "https://accounts.google.com";
  const expectedPath =
    provider === "github" ? "/login/oauth/authorize" : "/o/oauth2/v2/auth";
  if (
    target.origin !== expectedOrigin ||
    target.pathname !== expectedPath ||
    target.username ||
    target.password ||
    target.hash
  ) {
    throw new ApiProblemError({ status: 400, code: "OAUTH_REQUEST_INVALID" });
  }
  return target.href;
}

/** Start returns JSON, not a redirect. Validate the server URL before leaving the page. */
export async function beginOAuthLogin(
  provider: OAuthProvider,
  navigate: (url: string) => void = (url) => window.location.assign(url),
): Promise<void> {
  const { authorizationUrl } = await startOAuthLogin(provider);
  navigate(validateOAuthAuthorizeUrl(provider, authorizationUrl));
}

export async function beginGitHubLogin(
  navigate: (url: string) => void = (url) => window.location.assign(url),
): Promise<void> {
  await beginOAuthLogin("github", navigate);
}

export function githubLoginError(error: unknown): string {
  switch (toApiProblem(error).code) {
    case "OAUTH_CONSENT_DENIED":
      return "You cancelled sign-in with your provider.";
    case "OAUTH_ACCOUNT_CONFLICT":
      return "An account with this email already exists. Sign in with your existing method first, then link your provider in Account Security.";
    case "OAUTH_EMAIL_UNVERIFIED":
      return "Your provider account requires a verified primary email address to sign in.";
    case "OAUTH_PROVIDER_SCOPE_MISSING":
      return "Required profile and email permissions were not granted. Please try signing in again.";
    case "OAUTH_PROVIDER_UNAVAILABLE":
      return "Unable to verify your account with the sign-in provider right now. Please try again shortly.";
    case "SESSION_CHANGED":
      return "Your session changed while signing in. Please start again.";
    default:
      return "Unable to complete sign-in. The link may have expired or already been used. Please try again.";
  }
}
