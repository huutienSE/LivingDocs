import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation } from "@tanstack/react-query";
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

/**
 * Identity registration page enforcing client-side email and password constraints.
 */
export function RegisterPage() {
  const navigate = useNavigate();
  const [submitError, setSubmitError] = React.useState<string | null>(null);

  const {
    register,
    handleSubmit,
    formState: { errors },
  } = useForm<RegisterFormValues>({
    resolver: zodResolver(registerSchema),
    defaultValues: {
      email: "",
      password: "",
    },
  });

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
      subtitle="Register an account to get invited to an organization."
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
          <Input
            id="register-password"
            type="password"
            autoComplete="new-password"
            hasError={Boolean(errors.password)}
            aria-invalid={Boolean(errors.password)}
            {...register("password")}
          />
          {errors.password ? (
            <p className="text-xs text-[var(--danger-text)]">{errors.password.message}</p>
          ) : (
            <p className="text-xs text-[var(--text-muted)]">Must be 12–64 characters.</p>
          )}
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
