import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useForm } from "react-hook-form";
import { Link, useNavigate, useSearchParams } from "react-router-dom";
import { describeError } from "@/api/client/problem";
import { resolveHomeRoute, useAuth } from "@/auth/AuthProvider";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { AuthLayout } from "@/features/auth/AuthLayout";
import { beginGitHubLogin, githubLoginEnabled, githubLoginError } from "./githubLogin";
import { beginGoogleLogin, googleLoginEnabled } from "./googleLogin";
import { oauthLoginError } from "./oauthLogin";
import { loginSchema, type LoginFormValues } from "@/features/auth/schemas";

/**
 * Sign-in page authenticating local credentials and resolving user access scope.
 */
export function LoginPage() {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const { signIn, clearExpiredNotice } = useAuth();
  const [submitError, setSubmitError] = React.useState<string | null>(null);

  const [busyProvider, setBusyProvider] = React.useState<"github" | "google" | null>(null);

  const isExpiredReason = searchParams.get("reason") === "expired";
  const isRegistered = searchParams.get("registered") === "1";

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
    if (busyProvider) return;
    setSubmitError(null);
    clearExpiredNotice();
    try {
      const context = await signIn(values.email, values.password);
      navigate(resolveHomeRoute(context), { replace: true });
    } catch (error) {
      setSubmitError(describeError(error));
    }
  };

  const startProviderLogin = async (provider: "github" | "google") => {
    setBusyProvider(provider);
    setSubmitError(null);
    try {
      await (provider === "github" ? beginGitHubLogin() : beginGoogleLogin());
    } catch (error) {
      setSubmitError(provider === "github" ? githubLoginError(error) : oauthLoginError(error));
      setBusyProvider(null);
    }
  };

  return (
    <AuthLayout
      mode="login"
      title="Sign in to LivingDocs"
      subtitle="Enter your email and password to continue."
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

      {githubLoginEnabled() && (
        <Button
          type="button"
          variant="default"
          className="mb-4 w-full"
          disabled={Boolean(busyProvider) || isSubmitting}
          onClick={() => startProviderLogin("github")}
        >
          {busyProvider === "github" ? "Đang chuyển tới GitHub…" : "Đăng nhập bằng GitHub"}
        </Button>
      )}

      {googleLoginEnabled() && (
        <Button
          type="button"
          variant="default"
          className="mb-4 w-full"
          disabled={Boolean(busyProvider) || isSubmitting}
          onClick={() => startProviderLogin("google")}
        >
          {busyProvider === "google" ? "Đang chuyển tới Google…" : "Đăng nhập bằng Google"}
        </Button>
      )}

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
          <Input
            id="login-password"
            type="password"
            autoComplete="current-password"
            hasError={Boolean(errors.password)}
            aria-invalid={Boolean(errors.password)}
            {...register("password")}
          />
          {errors.password ? (
            <p className="text-xs text-[var(--danger-text)]">{errors.password.message}</p>
          ) : null}
        </div>

        <Button
          type="submit"
          variant="primary"
          className="mt-1 h-9 w-full"
          disabled={isSubmitting || Boolean(busyProvider)}
        >
          {isSubmitting ? "Signing in..." : "Sign in"}
        </Button>
      </form>
    </AuthLayout>
  );
}
