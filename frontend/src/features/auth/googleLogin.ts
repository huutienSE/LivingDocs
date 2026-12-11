import { ApiProblemError } from "@/api/client/problem";
import { startGoogleOAuth } from "@/api/authApi";

export function googleLoginEnabled(): boolean {
  return import.meta.env.VITE_GOOGLE_LOGIN_ENABLED === "true";
}

export async function beginGoogleLogin(navigate: (url: string) => void = url => window.location.assign(url)): Promise<void> {
  const { authorizationUrl } = await startGoogleOAuth();
  const target = new URL(authorizationUrl);
  if (target.origin !== "https://accounts.google.com" || target.pathname !== "/o/oauth2/v2/auth"
      || target.username || target.password || target.hash) {
    throw new ApiProblemError({ status: 400, code: "OAUTH_REQUEST_INVALID" });
  }
  navigate(target.href);
}
