import * as React from "react";
import { useSearchParams } from "react-router-dom";
import {
  startOAuthProviderLink,
  startOAuthReauthentication,
  verifyOAuthPasswordReauth,
  type OAuthProvider,
} from "@/api/authApi";
import { ApiProblemError, describeError } from "@/api/client/problem";
import { useAuth } from "@/auth/AuthProvider";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { cn } from "@/lib/utils";

const LINK_WINDOW_SECONDS = 300;

function validateProviderRedirectUrl(provider: OAuthProvider, rawUrl: string): string {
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

/**
 * Identity Security view managing session refresh, re-authentication proof, and OAuth linking.
 */
export function AccountSecurityPage() {
  const { accessContext, refreshAccessContext, isRefreshingContext, signOut, isSigningOut } = useAuth();
  const [searchParams] = useSearchParams();

  const [password, setPassword] = React.useState("");
  const [reauthSecondsLeft, setReauthSecondsLeft] = React.useState<number>(() =>
    searchParams.get("reauthenticated") === "1" ? LINK_WINDOW_SECONDS : 0,
  );
  const [busyAction, setBusyAction] = React.useState<string | null>(null);
  const [errorMessage, setErrorMessage] = React.useState<string | null>(null);
  const [noticeMessage, setNoticeMessage] = React.useState<string | null>(() => {
    if (searchParams.get("linked") === "1") {
      return "Sign-in provider linked to your LivingDocs account.";
    }
    if (searchParams.get("reauthenticated") === "1") {
      return "Identity verified. You can link a sign-in provider for the next 5 minutes.";
    }
    return null;
  });

  React.useEffect(() => {
    if (reauthSecondsLeft <= 0) {
      return undefined;
    }
    const timer = window.setInterval(() => {
      setReauthSecondsLeft((prev) => (prev <= 1 ? 0 : prev - 1));
    }, 1000);
    return () => window.clearInterval(timer);
  }, [reauthSecondsLeft]);

  const handlePasswordReauth = async (event: React.FormEvent) => {
    event.preventDefault();
    if (!password) {
      setErrorMessage("Enter your current password to verify your identity.");
      return;
    }
    setBusyAction("password-reauth");
    setErrorMessage(null);
    setNoticeMessage(null);
    try {
      await verifyOAuthPasswordReauth(password);
      setPassword("");
      setReauthSecondsLeft(LINK_WINDOW_SECONDS);
      setNoticeMessage("Identity verified. Choose a provider below to complete linking.");
    } catch (error) {
      setErrorMessage(describeError(error));
    } finally {
      setBusyAction(null);
    }
  };

  const handleProviderReauth = async (provider: OAuthProvider) => {
    setBusyAction(`reauth-${provider}`);
    setErrorMessage(null);
    setNoticeMessage(null);
    try {
      const { authorizationUrl } = await startOAuthReauthentication(provider);
      window.location.assign(validateProviderRedirectUrl(provider, authorizationUrl));
    } catch (error) {
      setErrorMessage(describeError(error));
      setBusyAction(null);
    }
  };

  const handleProviderLink = async (provider: OAuthProvider) => {
    setBusyAction(`link-${provider}`);
    setErrorMessage(null);
    setNoticeMessage(null);
    try {
      const { authorizationUrl } = await startOAuthProviderLink(provider);
      window.location.assign(validateProviderRedirectUrl(provider, authorizationUrl));
    } catch (error) {
      setErrorMessage(describeError(error));
      setBusyAction(null);
    }
  };

  const mins = Math.floor(reauthSecondsLeft / 60);
  const secs = String(reauthSecondsLeft % 60).padStart(2, "0");
  const linkUnlocked = reauthSecondsLeft > 0;

  return (
    <div className="space-y-4">
      <div className="border-b border-[var(--border-hairline)] pb-3.5">
        <h1 className="text-xl font-semibold tracking-tight text-[var(--text-primary)]">
          Security &amp; Sign-in Methods
        </h1>
        <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
          Manage your active session and complete recent verification before linking an external provider.
        </p>
      </div>

      {errorMessage ? <Alert variant="danger">{errorMessage}</Alert> : null}
      {noticeMessage ? <Alert variant="success">{noticeMessage}</Alert> : null}

      <Card className="p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="text-sm font-semibold text-[var(--text-primary)]">Active Browser Session</h2>
            <p className="mt-0.5 text-xs text-[var(--text-secondary)]">
              Access token is kept in memory only. Signed in as{" "}
              <strong className="text-[var(--text-primary)]">
                {accessContext?.email || accessContext?.identityId}
              </strong>
              .
            </p>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <Button
              size="sm"
              onClick={() => void refreshAccessContext()}
              disabled={isRefreshingContext}
            >
              {isRefreshingContext ? "Refreshing..." : "Refresh Access Context"}
            </Button>
            <Button
              size="sm"
              variant="dangerOutline"
              onClick={() => void signOut()}
              disabled={isSigningOut}
            >
              {isSigningOut ? "Signing out..." : "Sign out"}
            </Button>
          </div>
        </div>
      </Card>

      <Card className="space-y-4 p-5">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="text-sm font-semibold text-[var(--text-primary)]">
              Connected Sign-in Providers (GitHub &amp; Google)
            </h2>
            <p className="mt-0.5 text-xs text-[var(--text-secondary)]">
              Account linking requires fresh re-authentication proof within the last 5 minutes.
            </p>
          </div>
          <Lozenge tone={linkUnlocked ? "success" : "pending"}>
            {linkUnlocked ? `Unlocked (${mins}:${secs})` : "Verification required"}
          </Lozenge>
        </div>

        <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
          <div
            className={cn(
              "space-y-3 rounded-[4px] border p-4",
              !linkUnlocked
                ? "border-[var(--accent-border)] bg-[var(--bg-selected)]"
                : "border-[var(--border-default)] bg-[var(--bg-canvas)]",
            )}
          >
            <div className="flex items-center justify-between">
              <strong className="text-[13px] text-[var(--text-primary)]">
                Step 1: Verify your identity
              </strong>
              {linkUnlocked ? <Lozenge tone="success">Verified</Lozenge> : null}
            </div>
            <form onSubmit={handlePasswordReauth} className="space-y-2.5">
              <div className="space-y-1">
                <Label htmlFor="security-reauth-password">Current password</Label>
                <Input
                  id="security-reauth-password"
                  type="password"
                  autoComplete="current-password"
                  value={password}
                  onChange={(event) => setPassword(event.target.value)}
                  disabled={busyAction !== null}
                />
              </div>
              <Button
                type="submit"
                size="sm"
                variant="primary"
                disabled={busyAction !== null}
              >
                {busyAction === "password-reauth" ? "Verifying..." : "Verify password"}
              </Button>
            </form>
            <div className="flex flex-wrap items-center gap-2 border-t border-[var(--border-hairline)] pt-2.5">
              <span className="text-xs text-[var(--text-secondary)]">Or re-authenticate via:</span>
              <Button
                size="sm"
                onClick={() => void handleProviderReauth("github")}
                disabled={busyAction !== null}
              >
                GitHub
              </Button>
              <Button
                size="sm"
                onClick={() => void handleProviderReauth("google")}
                disabled={busyAction !== null}
              >
                Google
              </Button>
            </div>
          </div>

          <div
            className={cn(
              "space-y-3 rounded-[4px] border p-4",
              linkUnlocked
                ? "border-[var(--accent-border)] bg-[var(--bg-selected)]"
                : "border-[var(--border-default)] bg-[var(--bg-canvas)]",
            )}
          >
            <strong className="block text-[13px] text-[var(--text-primary)]">
              Step 2: Link an external sign-in provider
            </strong>
            <p className="text-xs text-[var(--text-secondary)]">
              {linkUnlocked
                ? `Verification window active for ${mins}:${secs}. Select a provider to bind it to this account.`
                : "Complete Step 1 first to unlock provider linking."}
            </p>
            <div className="flex flex-wrap gap-2">
              <Button
                size="sm"
                variant="primary"
                disabled={!linkUnlocked || busyAction !== null}
                onClick={() => void handleProviderLink("github")}
              >
                {busyAction === "link-github" ? "Redirecting..." : "Link GitHub"}
              </Button>
              <Button
                size="sm"
                variant="primary"
                disabled={!linkUnlocked || busyAction !== null}
                onClick={() => void handleProviderLink("google")}
              >
                {busyAction === "link-google" ? "Redirecting..." : "Link Google"}
              </Button>
            </div>
          </div>
        </div>
      </Card>
    </div>
  );
}
