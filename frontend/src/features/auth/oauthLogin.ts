import { toApiProblem } from "@/api/client/problem";

export function oauthLoginEnabled(): boolean {
  return import.meta.env.VITE_GITHUB_LOGIN_ENABLED === "true"
    || import.meta.env.VITE_GOOGLE_LOGIN_ENABLED === "true";
}

export function oauthLoginError(error: unknown): string {
  switch (toApiProblem(error).code) {
    case "OAUTH_CONSENT_DENIED": return "Bạn đã hủy cấp quyền đăng nhập.";
    case "OAUTH_ACCOUNT_CONFLICT": return "Email này đã có tài khoản LivingDocs. Hãy đăng nhập bằng phương thức hiện có.";
    case "OAUTH_EMAIL_UNVERIFIED": return "Tài khoản cần email đã được xác minh để tạo tài khoản LivingDocs.";
    case "OAUTH_PROVIDER_SCOPE_MISSING": return "Chưa được cấp đủ quyền đăng nhập. Hãy bắt đầu lại.";
    case "OAUTH_PROVIDER_UNAVAILABLE": return "Chưa thể xác minh tài khoản. Vui lòng bắt đầu đăng nhập lại sau.";
    case "SESSION_CHANGED": return "Phiên đăng nhập đã thay đổi. Vui lòng bắt đầu lại.";
    default: return "Không thể hoàn tất đăng nhập. Liên kết có thể đã hết hạn hoặc đã được sử dụng. Hãy bắt đầu lại.";
  }
}
