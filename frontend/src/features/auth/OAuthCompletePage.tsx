import * as React from "react";
import { Link, useNavigate } from "react-router-dom";
import { type AccessContext } from "@/api/authApi";
import { resolveHomeRoute, useAuth } from "@/auth/AuthProvider";
import { Alert } from "@/components/ui/alert";
import { githubLoginEnabled, githubLoginError } from "./githubLogin";

export function OAuthCompletePage() {
  const { completeOAuthSignIn } = useAuth();
  const navigate = useNavigate();
  const completion = React.useRef<Promise<AccessContext> | null>(null);
  const [error, setError] = React.useState<string | null>(null);
  const enabled = githubLoginEnabled();

  React.useEffect(() => {
    if (!enabled) return;
    let active = true;
    // Reuse the same promise during StrictMode's effect replay. Never retry a spent POST.
    completion.current ??= completeOAuthSignIn();
    completion.current.then(
      context => { if (active) navigate(resolveHomeRoute(context), { replace: true }); },
      failure => { if (active) setError(githubLoginError(failure)); },
    );
    return () => { active = false; };
  }, [enabled, completeOAuthSignIn, navigate]);

  return <main className="mx-auto max-w-lg space-y-4 px-4 pt-16" aria-live="polite">
    <h1 className="text-xl font-semibold">Đăng nhập GitHub</h1>
    {!enabled ? <Alert variant="warning">Đăng nhập GitHub chưa được bật.</Alert>
      : error ? <Alert variant="danger">{error}</Alert>
        : <p>Đang hoàn tất đăng nhập…</p>}
    {(!enabled || error) && <Link to="/login" className="text-[var(--accent-primary)] underline">Quay lại đăng nhập</Link>}
  </main>;
}
