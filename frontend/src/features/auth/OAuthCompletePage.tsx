import * as React from "react";
import { ArrowLeft } from "lucide-react";
import { Link, useNavigate } from "react-router-dom";
import { completeOAuthFlow } from "@/api/authApi";
import { resolveHomeRoute, useAuth } from "@/auth/AuthProvider";
import { BrandMark } from "@/components/shared/BrandMark";
import { LoadingState } from "@/components/shared/LoadingState";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import {
  githubLoginEnabled,
  githubLoginError,
  googleLoginEnabled,
} from "./githubLogin";

/**
 * Completes an OAuth sign-in, provider link, or re-authentication callback cleanly.
 */
export function OAuthCompletePage() {
  const { status, completeOAuthSignIn } = useAuth();
  const navigate = useNavigate();
  const completion = React.useRef<Promise<unknown> | null>(null);
  const statusRef = React.useRef(status);
  statusRef.current = status;
  const [error, setError] = React.useState<string | null>(null);
  const enabled = githubLoginEnabled() || googleLoginEnabled();

  React.useEffect(() => {
    if (!enabled) return;
    let active = true;
    // Reuse the same promise during StrictMode's effect replay. Never retry a spent POST.
    if (!completion.current) {
      completion.current =
        statusRef.current === "authenticated"
          ? completeOAuthFlow().then((outcome) => {
              if (!active) return;
              if (outcome.kind === "OAUTH_LINKED") {
                navigate("/account/security?linked=1", { replace: true });
                return;
              }
              if (outcome.kind === "OAUTH_REAUTHENTICATED") {
                navigate("/account/security?reauthenticated=1", { replace: true });
                return;
              }
              navigate("/", { replace: true });
            })
          : completeOAuthSignIn().then((context) => {
              if (active) navigate(resolveHomeRoute(context), { replace: true });
            });
    }
    completion.current.catch((failure) => {
      if (active) setError(githubLoginError(failure));
    });
    return () => {
      active = false;
    };
  }, [enabled, completeOAuthSignIn, navigate]);

  return (
    <div className="flex min-h-screen flex-col bg-[var(--bg-canvas)]">
      <header className="flex h-[52px] items-center justify-between border-b border-[var(--border-default)] bg-[var(--bg-surface)] px-5 sm:px-7">
        <Link to="/" className="no-underline">
          <BrandMark />
        </Link>
        <Link to="/login" className="no-underline">
          <Button size="sm">
            <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
            Back to sign in
          </Button>
        </Link>
      </header>

      <main className="mx-auto flex w-full max-w-lg flex-1 items-center justify-center px-4 py-12" aria-live="polite">
        <Card className="w-full space-y-4 p-6">
          <div>
            <h1 className="text-lg font-semibold text-[var(--text-primary)]">
              Sign-in Verification
            </h1>
            <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
              Completing provider verification with LivingDocs.
            </p>
          </div>

          {!enabled ? (
            <Alert variant="warning">GitHub sign-in is not enabled.</Alert>
          ) : error ? (
            <Alert variant="danger">{error}</Alert>
          ) : (
            <LoadingState label="Completing sign-in..." />
          )}

          {!enabled || error ? (
            <div>
              <Link
                to={status === "authenticated" ? "/account/security" : "/login"}
                className="text-sm font-medium text-[var(--accent-primary)] hover:underline"
              >
                {status === "authenticated" ? "Return to Security Settings" : "Back to sign in"}
              </Link>
            </div>
          ) : null}
        </Card>
      </main>
    </div>
  );
}
