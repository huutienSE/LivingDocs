import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { Eye, EyeOff } from "lucide-react";
import { useForm } from "react-hook-form";
import { Link, useNavigate, useSearchParams } from "react-router-dom";
import { type OAuthProvider } from "@/api/authApi";
import { describeError } from "@/api/client/problem";
import { resolveHomeRoute, useAuth } from "@/auth/AuthProvider";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { AuthLayout } from "@/features/auth/AuthLayout";
import {
  beginGitHubLogin,
  beginOAuthLogin,
  githubLoginEnabled,
  githubLoginError,
  googleLoginEnabled,
} from "./githubLogin";
import { loginSchema, type LoginFormValues } from "@/features/auth/schemas";

/**
 * Sign-in page authenticating local credentials or external OAuth providers.
 */
export function LoginPage() {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const { signIn, clearExpiredNotice } = useAuth();
  const [submitError, setSubmitError] = React.useState<string | null>(null);
  const [oauthBusy, setOauthBusy] = React.useState<OAuthProvider | null>(null);
  const [showPassword, setShowPassword] = React.useState(false);

  const isExpiredReason = searchParams.get("reason") === "expired";
  const isRegistered = searchParams.get("registered") === "1";
  const hasGithub = githubLoginEnabled();
  const hasGoogle = googleLoginEnabled();

  const {
    register,
    handleSubmit,
    formState: { errors, isSubmitting },
  } = useForm<LoginFormValues>({
    resolver: zodResolver(loginSchema),
    defaultValues: {
      email: "",
      password: "",
    },
  });

  const onSubmit = async (values: LoginFormValues) => {
    setSubmitError(null);
    clearExpiredNotice();
    try {
      const context = await signIn(values.email, values.password);
      navigate(resolveHomeRoute(context), { replace: true });
    } catch (error) {
      setSubmitError(describeError(error));
    }
  };

  const handleOAuthStart = async (provider: OAuthProvider) => {
    setOauthBusy(provider);
    setSubmitError(null);
    try {
      if (provider === "github") {
        await beginGitHubLogin();
      } else {
        await beginOAuthLogin(provider);
      }
    } catch (error) {
      setSubmitError(githubLoginError(error));
      setOauthBusy(null);
    }
  };

  return (
    <AuthLayout
      mode="login"
      title="Sign in to LivingDocs"
      subtitle="Enter your email and password or continue with a connected provider."
      footerPrompt={
        <>
          New to LivingDocs?{" "}
          <Link to="/register" className="font-medium text-[var(--accent-primary)] hover:underline">
            Create an account
          </Link>
        </>
      }
    >
      {submitError ? (
        <Alert variant="danger" className="mb-3.5">
          {submitError}
        </Alert>
      ) : null}

      {!submitError && isExpiredReason ? (
        <Alert variant="warning" className="mb-3.5">
          <strong>Session expired.</strong> Sign in again to continue.
        </Alert>
      ) : null}

      {!submitError && !isExpiredReason && isRegistered ? (
        <Alert variant="success" className="mb-3.5">
          <strong>Account created.</strong> Sign in to continue.
        </Alert>
      ) : null}

      {hasGithub || hasGoogle ? (
        <>
          <div className="space-y-2">
            {hasGithub ? (
              <Button
                type="button"
                variant="default"
                className="w-full"
                disabled={oauthBusy !== null || isSubmitting}
                onClick={() => void handleOAuthStart("github")}
              >
                {oauthBusy === "github" ? "Redirecting to GitHub..." : "Continue with GitHub"}
              </Button>
            ) : null}
            {hasGoogle ? (
              <Button
                type="button"
                variant="default"
                className="w-full"
                disabled={oauthBusy !== null || isSubmitting}
                onClick={() => void handleOAuthStart("google")}
              >
                {oauthBusy === "google" ? "Redirecting to Google..." : "Continue with Google"}
              </Button>
            ) : null}
          </div>

          <div className="my-3.5 flex items-center gap-2.5 text-[11px] font-medium uppercase tracking-[0.04em] text-[var(--text-muted)]">
            <span className="h-px flex-1 bg-[var(--border-hairline)]" />
            <span>or continue with email</span>
            <span className="h-px flex-1 bg-[var(--border-hairline)]" />
          </div>
        </>
      ) : null}

      <form onSubmit={handleSubmit(onSubmit)} noValidate className="space-y-3.5">
        <div className="flex flex-col gap-1.5">
          <Label htmlFor="login-email">Email</Label>
          <Input
            id="login-email"
            type="email"
            autoComplete="email"
            hasError={Boolean(errors.email)}
            aria-invalid={Boolean(errors.email)}
            {...register("email")}
          />
          {errors.email ? (
            <p className="text-xs text-[var(--danger-text)]">{errors.email.message}</p>
          ) : null}
        </div>

        <div className="flex flex-col gap-1.5">
          <Label htmlFor="login-password">Password</Label>
          <div className="relative flex items-center">
            <Input
              id="login-password"
              type={showPassword ? "text" : "password"}
              autoComplete="current-password"
              className="pr-9"
              hasError={Boolean(errors.password)}
              aria-invalid={Boolean(errors.password)}
              {...register("password")}
            />
            <button
              type="button"
              aria-label={showPassword ? "Hide password" : "Show password"}
              onClick={() => setShowPassword((prev) => !prev)}
              className="absolute right-1.5 grid h-7 w-7 place-items-center rounded-[4px] text-[var(--text-secondary)] hover:bg-[var(--bg-hover)] hover:text-[var(--text-primary)]"
            >
              {showPassword ? (
                <EyeOff className="h-3.5 w-3.5" aria-hidden="true" />
              ) : (
                <Eye className="h-3.5 w-3.5" aria-hidden="true" />
              )}
            </button>
          </div>
          {errors.password ? (
            <p className="text-xs text-[var(--danger-text)]">{errors.password.message}</p>
          ) : null}
        </div>

        <Button
          type="submit"
          variant="primary"
          className="mt-1 h-9 w-full"
          disabled={isSubmitting || oauthBusy !== null}
        >
          {isSubmitting ? "Signing in..." : "Sign in"}
        </Button>
      </form>
    </AuthLayout>
  );
}
