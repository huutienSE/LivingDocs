import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation } from "@tanstack/react-query";
import { Check, Eye, EyeOff } from "lucide-react";
import { useForm } from "react-hook-form";
import { Link, useNavigate } from "react-router-dom";
import { registerIdentity } from "@/api/authApi";
import { describeError } from "@/api/client/problem";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { AuthLayout } from "@/features/auth/AuthLayout";
import { registerSchema, type RegisterFormValues } from "@/features/auth/schemas";
import { utf8ByteLength } from "@/lib/format";
import { cn } from "@/lib/utils";

/**
 * Identity registration page enforcing client-side email and password byte/length constraints.
 */
export function RegisterPage() {
  const navigate = useNavigate();
  const [submitError, setSubmitError] = React.useState<string | null>(null);
  const [showPassword, setShowPassword] = React.useState(false);

  const {
    register,
    handleSubmit,
    watch,
    formState: { errors },
  } = useForm<RegisterFormValues>({
    resolver: zodResolver(registerSchema),
    defaultValues: {
      email: "",
      password: "",
    },
  });

  const passwordValue = watch("password") ?? "";
  const charCount = passwordValue.length;
  const byteCount = utf8ByteLength(passwordValue);
  const lengthValid = charCount >= 12 && charCount <= 64;
  const bytesValid = charCount > 0 && byteCount <= 72;

  const mutation = useMutation({
    mutationFn: registerIdentity,
    onSuccess: () => {
      navigate("/login?registered=1", { replace: true });
    },
    onError: (error) => {
      setSubmitError(describeError(error));
    },
  });

  const onSubmit = (values: RegisterFormValues) => {
    setSubmitError(null);
    mutation.mutate(values);
  };

  return (
    <AuthLayout
      mode="register"
      title="Create your account"
      subtitle="Register an account to join or request an organization."
      footerPrompt={
        <>
          Already have an account?{" "}
          <Link to="/login" className="font-medium text-[var(--accent-primary)] hover:underline">
            Sign in
          </Link>
        </>
      }
    >
      {submitError ? (
        <Alert variant="danger" className="mb-3.5">
          {submitError}
        </Alert>
      ) : null}

      <form onSubmit={handleSubmit(onSubmit)} noValidate className="space-y-3.5">
        <div className="flex flex-col gap-1.5">
          <Label htmlFor="register-email">Email</Label>
          <Input
            id="register-email"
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
          <Label htmlFor="register-password">Password</Label>
          <div className="relative flex items-center">
            <Input
              id="register-password"
              type={showPassword ? "text" : "password"}
              autoComplete="new-password"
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

          <div className="space-y-1 rounded-[4px] border border-[var(--border-hairline)] bg-[var(--bg-canvas)] px-2.5 py-2 text-xs">
            <div className={cn("flex items-center justify-between gap-2", lengthValid ? "text-[var(--success-text)]" : "text-[var(--text-secondary)]")}>
              <span className="flex items-center gap-1.5">
                <Check className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                12–64 characters
              </span>
              <span className="font-mono-meta tabular-nums">{charCount} chars</span>
            </div>
            <div className={cn("flex items-center justify-between gap-2", bytesValid ? "text-[var(--success-text)]" : "text-[var(--text-secondary)]")}>
              <span className="flex items-center gap-1.5">
                <Check className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                Maximum 72 bytes UTF-8
              </span>
              <span className="font-mono-meta tabular-nums">{byteCount} bytes</span>
            </div>
          </div>
        </div>

        <Button
          type="submit"
          variant="primary"
          className="mt-1 h-9 w-full"
          disabled={mutation.isPending}
        >
          {mutation.isPending ? "Creating account..." : "Create account"}
        </Button>
      </form>
    </AuthLayout>
  );
}
