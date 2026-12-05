import * as React from "react";
import { RefreshCw } from "lucide-react";
import { useNavigate } from "react-router-dom";
import { describeError } from "@/api/client/problem";
import { resolveHomeRoute, useAuth } from "@/auth/AuthProvider";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";

/**
 * Post-login onboarding panel displaying account assignment status and manual refresh.
 */
export function OnboardingPage() {
  const navigate = useNavigate();
  const { accessContext, refreshAccessContext, isRefreshingContext } = useAuth();
  const [refreshError, setRefreshError] = React.useState<string | null>(null);

  if (!accessContext) {
    return null;
  }

  const hasTenant = accessContext.tenantId !== null;

  const handleRefresh = async () => {
    setRefreshError(null);
    try {
      const updated = await refreshAccessContext();
      if (updated) {
        const nextRoute = resolveHomeRoute(updated);
        if (nextRoute !== "/onboarding") {
          navigate(nextRoute, { replace: true });
        }
      }
    } catch (error) {
      setRefreshError(describeError(error));
    }
  };

  return (
    <Card className="p-6">
      <div className="flex flex-col justify-between gap-4 sm:flex-row sm:items-start">
        <div>
          <Lozenge tone="pending">Pending Setup</Lozenge>
          <h1 className="mt-2.5 text-xl font-semibold text-[var(--text-primary)]">
            {hasTenant ? "Waiting for workspace access" : "You're not in an organization yet"}
          </h1>
          <p className="mt-1.5 max-w-[520px] text-[13px] text-[var(--text-secondary)]">
            {hasTenant
              ? "Your account belongs to an organization, but you have not been added to a workspace yet."
              : "Your account is active. Ask an organization owner to invite your email, then refresh this page to continue."}
          </p>
        </div>

        <Button
          variant="primary"
          size="sm"
          onClick={handleRefresh}
          disabled={isRefreshingContext}
        >
          <RefreshCw
            className={isRefreshingContext ? "h-3.5 w-3.5 animate-spin" : "h-3.5 w-3.5"}
            aria-hidden="true"
          />
          {isRefreshingContext ? "Refreshing..." : "Refresh"}
        </Button>
      </div>

      {refreshError ? (
        <Alert variant="danger" className="mt-4">
          {refreshError}
        </Alert>
      ) : null}

      <div className="mt-4 grid grid-cols-1 gap-3 sm:grid-cols-2">
        <div className="rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-3.5 py-3">
          <div className="mb-1 text-[11px] font-semibold uppercase text-[var(--text-muted)]">
            Account ID
          </div>
          <div className="font-mono-meta break-all text-[var(--text-primary)]">
            {accessContext.identityId}
          </div>
        </div>
        <div className="rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-3.5 py-3">
          <div className="mb-1 text-[11px] font-semibold uppercase text-[var(--text-muted)]">
            Organization Status
          </div>
          <div className="text-[13px] font-medium text-[var(--text-primary)]">
            {hasTenant ? "Assigned — awaiting workspace role" : "Waiting for invitation"}
          </div>
        </div>
      </div>

      {!hasTenant ? (
        <Alert variant="info" className="mt-4">
          Pending invitations will appear here once an owner sends an invite to your registered email.
        </Alert>
      ) : null}
    </Card>
  );
}
