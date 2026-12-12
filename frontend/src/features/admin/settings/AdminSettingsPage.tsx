import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { describeError, isEndpointNotImplemented } from "@/api/client/problem";
import { queryKeys } from "@/api/queryKeys";
import { fetchTenantDetails, updateTenantDetails } from "@/api/tenantAdminApi";
import { useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";

/**
 * Organization Settings page with graceful read-only fallback when candidate tenant
 * details endpoints are not yet enabled in the environment.
 */
export function AdminSettingsPage() {
  const { accessContext, refreshAccessContext } = useAuth();
  const queryClient = useQueryClient();
  const tenantId = accessContext?.tenantId ?? "";

  const [displayName, setDisplayName] = React.useState(accessContext?.tenantName ?? "");
  const [saveMessage, setSaveMessage] = React.useState<string | null>(null);
  const [saveError, setSaveError] = React.useState<string | null>(null);

  const detailsQuery = useQuery({
    queryKey: queryKeys.tenantDetails(tenantId),
    queryFn: ({ signal }) => fetchTenantDetails(tenantId, signal),
    enabled: Boolean(tenantId),
    retry: false,
  });

  const isUnavailable = detailsQuery.isError && isEndpointNotImplemented(detailsQuery.error);

  React.useEffect(() => {
    if (detailsQuery.data) {
      setDisplayName(detailsQuery.data.displayName);
    } else if (accessContext?.tenantName) {
      setDisplayName(accessContext.tenantName);
    }
  }, [detailsQuery.data, accessContext?.tenantName]);

  const saveMutation = useMutation({
    mutationFn: (nextName: string) => updateTenantDetails(tenantId, nextName),
    onMutate: () => {
      setSaveMessage(null);
      setSaveError(null);
    },
    onSuccess: async (updated) => {
      queryClient.setQueryData(queryKeys.tenantDetails(tenantId), updated);
      setDisplayName(updated.displayName);
      setSaveMessage("Organization settings updated.");
      await refreshAccessContext();
    },
    onError: (error) => {
      if (isEndpointNotImplemented(error)) {
        setSaveError("Organization renaming is not enabled in this environment yet.");
        return;
      }
      setSaveError(describeError(error));
    },
  });

  if (!accessContext || !tenantId) {
    return null;
  }

  const handleSubmit = (event: React.FormEvent) => {
    event.preventDefault();
    const trimmed = displayName.trim();
    if (!trimmed) {
      setSaveError("Organization display name is required.");
      return;
    }
    saveMutation.mutate(trimmed);
  };

  return (
    <div className="space-y-4">
      <div className="border-b border-[var(--border-hairline)] pb-3.5">
        <h1 className="text-lg font-semibold tracking-[-0.01em] text-[var(--text-primary)]">
          Organization Settings
        </h1>
        <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
          Manage your organization profile, view current status, and review governance defaults.
        </p>
      </div>

      <Card className="p-5">
        <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="text-sm font-semibold text-[var(--text-primary)]">Organization Profile</h2>
            <p className="mt-0.5 text-xs text-[var(--text-secondary)]">
              Visible to all members across workspaces and access invitations.
            </p>
          </div>
          <div className="flex items-center gap-2">
            <Lozenge tone="success">{detailsQuery.data?.status ?? "ACTIVE"}</Lozenge>
            <CopyableId value={tenantId} />
          </div>
        </div>

        {isUnavailable ? (
          <Alert variant="info" className="mb-3">
            Organization settings updates are not enabled in this environment yet. Current organization metadata is shown in read-only mode.
          </Alert>
        ) : detailsQuery.isError ? (
          <Alert variant="danger" className="mb-3">
            {describeError(detailsQuery.error)}
          </Alert>
        ) : null}

        {saveError ? <Alert variant="danger" className="mb-3">{saveError}</Alert> : null}
        {saveMessage ? <Alert variant="success" className="mb-3">{saveMessage}</Alert> : null}

        <form onSubmit={handleSubmit} className="max-w-lg space-y-3">
          <div className="space-y-1">
            <Label htmlFor="admin-tenant-display-name">Organization display name</Label>
            <Input
              id="admin-tenant-display-name"
              value={displayName}
              onChange={(event) => setDisplayName(event.target.value)}
              readOnly={isUnavailable}
              disabled={saveMutation.isPending}
              maxLength={255}
            />
          </div>
          <Button
            type="submit"
            size="sm"
            variant="primary"
            disabled={isUnavailable || detailsQuery.isPending || saveMutation.isPending}
          >
            {saveMutation.isPending ? "Saving..." : "Save organization settings"}
          </Button>
        </form>
      </Card>

      <Card className="p-5">
        <h2 className="mb-3 text-sm font-semibold text-[var(--text-primary)]">Governance Defaults</h2>
        <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
          <div className="rounded-[4px] border border-[var(--border-hairline)] bg-[var(--bg-canvas)] p-3">
            <div className="text-xs font-semibold text-[var(--text-primary)]">
              Self-Verification Guard
            </div>
            <p className="mt-1 text-xs text-[var(--text-secondary)]">
              Owners cannot verify their own repository access requests; another owner must verify.
            </p>
          </div>
          <div className="rounded-[4px] border border-[var(--border-hairline)] bg-[var(--bg-canvas)] p-3">
            <div className="text-xs font-semibold text-[var(--text-primary)]">
              Strict Review Separation
            </div>
            <p className="mt-1 text-xs text-[var(--text-secondary)]">
              Authors, Staff Reviewers, and Final Managers enforce non-self-approval rules.
            </p>
          </div>
          <div className="rounded-[4px] border border-[var(--border-hairline)] bg-[var(--bg-canvas)] p-3">
            <div className="text-xs font-semibold text-[var(--text-primary)]">
              Invitation Expiry
            </div>
            <p className="mt-1 text-xs text-[var(--text-secondary)]">
              Pending invitations expire automatically if not accepted within 7 days.
            </p>
          </div>
        </div>
      </Card>
    </div>
  );
}
