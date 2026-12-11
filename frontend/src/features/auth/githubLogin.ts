import { ApiProblemError, toApiProblem } from "@/api/client/problem";
import { startGitHubOAuth } from "@/api/authApi";

export function githubLoginEnabled(): boolean {
  return import.meta.env.VITE_GITHUB_LOGIN_ENABLED === "true";
}

/** Start returns JSON, not a redirect. Validate the server URL before leaving the page. */
export async function beginGitHubLogin(navigate: (url: string) => void = url => window.location.assign(url)): Promise<void> {
  const { authorizationUrl } = await startGitHubOAuth();
  const target = new URL(authorizationUrl);
  if (target.origin !== "https://github.com" || target.pathname !== "/login/oauth/authorize"
      || target.username || target.password || target.hash) {
    throw new ApiProblemError({ status: 400, code: "OAUTH_REQUEST_INVALID" });
  }
  navigate(target.href);
}

export function githubLoginError(error: unknown): string {
  switch (toApiProblem(error).code) {
    case "OAUTH_CONSENT_DENIED": return "Bạn đã hủy cấp quyền đăng nhập GitHub.";
    case "OAUTH_ACCOUNT_CONFLICT": return "Email này đã có tài khoản LivingDocs. Hãy đăng nhập bằng phương thức hiện có.";
    case "OAUTH_EMAIL_UNVERIFIED": return "Tài khoản GitHub cần email chính đã được xác minh để tạo tài khoản LivingDocs.";
    case "OAUTH_PROVIDER_SCOPE_MISSING": return "Chưa được cấp đủ quyền đọc thông tin và email GitHub. Hãy bắt đầu đăng nhập lại.";
    case "OAUTH_PROVIDER_UNAVAILABLE": return "Chưa thể xác minh tài khoản với GitHub. Vui lòng bắt đầu đăng nhập lại sau.";
    case "SESSION_CHANGED": return "Phiên đăng nhập đã thay đổi. Vui lòng bắt đầu lại.";
    default: return "Không thể hoàn tất đăng nhập GitHub. Liên kết có thể đã hết hạn hoặc đã được sử dụng. Hãy bắt đầu lại.";
  }
}
