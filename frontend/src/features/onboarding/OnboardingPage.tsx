import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { RefreshCw } from "lucide-react";
import { useNavigate } from "react-router-dom";
import { ApiProblemError, describeError } from "@/api/client/problem";
import { queryKeys } from "@/api/queryKeys";
import {
  acceptInvitation,
  listOwnInvitations,
  type TenantInvitation,
} from "@/api/tenantAdminApi";
import { resolveHomeRoute, useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { formatDateTime, formatStatusLabel, statusTone } from "@/lib/format";

/**
 * Post-login onboarding panel displaying account assignment status and pending organization invitations.
 */
export function OnboardingPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { accessContext, refreshAccessContext, isRefreshingContext } = useAuth();
  const [refreshError, setRefreshError] = React.useState<string | null>(null);
  const [actionError, setActionError] = React.useState<string | null>(null);
  const [acceptedNotice, setAcceptedNotice] = React.useState<string | null>(null);
  const [acceptingId, setAcceptingId] = React.useState<string | null>(null);

  const hasTenant = Boolean(accessContext?.tenantId);

  const invitationsQuery = useQuery({
    queryKey: queryKeys.ownInvitations,
    queryFn: listOwnInvitations,
    enabled: Boolean(accessContext) && !hasTenant,
  });

  const acceptMutation = useMutation({
    mutationFn: (invitationId: string) => acceptInvitation(invitationId),
    onMutate: (invitationId) => {
      setActionError(null);
      setAcceptedNotice(null);
      setAcceptingId(invitationId);
    },
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: queryKeys.ownInvitations });
      const updated = await refreshAccessContext();
      if (updated) {
        const nextRoute = resolveHomeRoute(updated);
        if (nextRoute !== "/onboarding") {
          navigate(nextRoute, { replace: true });
          return;
        }
      }
      setAcceptedNotice("Invitation accepted. Waiting for an owner to assign your workspace.");
    },
    onError: async (error) => {
      setActionError(describeError(error));
      if (error instanceof ApiProblemError && (error.status === 403 || error.status === 409)) {
        await queryClient.invalidateQueries({ queryKey: queryKeys.ownInvitations });
      }
    },
    onSettled: () => {
      setAcceptingId(null);
    },
  });

  if (!accessContext) {
    return null;
  }

  const handleRefresh = async () => {
    setRefreshError(null);
    setActionError(null);
    try {
      const [updated] = await Promise.all([
        refreshAccessContext(),
        !hasTenant ? invitationsQuery.refetch() : Promise.resolve(null),
      ]);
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

  const invitations: TenantInvitation[] = invitationsQuery.data ?? [];

  return (
    <div className="space-y-4">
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
                : "Your account is active. Accept a pending invitation below or ask an organization owner to invite your email."}
            </p>
          </div>

          <Button
            variant="primary"
            size="sm"
            onClick={() => void handleRefresh()}
            disabled={isRefreshingContext || invitationsQuery.isFetching}
          >
            <RefreshCw
              className={
                isRefreshingContext || invitationsQuery.isFetching
                  ? "h-3.5 w-3.5 animate-spin"
                  : "h-3.5 w-3.5"
              }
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

        {acceptedNotice ? (
          <Alert variant="success" className="mt-4">
            {acceptedNotice}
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
      </Card>

      {!hasTenant ? (
        <Card className="p-6">
          <div className="mb-3 flex items-center justify-between">
            <div>
              <h2 className="text-sm font-semibold text-[var(--text-primary)]">
                Pending Invitations
              </h2>
              <p className="mt-0.5 text-xs text-[var(--text-secondary)]">
                Invitations sent to your registered email address appear here.
              </p>
            </div>
            <span className="text-xs text-[var(--text-muted)]">
              {invitations.length} {invitations.length === 1 ? "invitation" : "invitations"}
            </span>
          </div>

          {actionError ? (
            <Alert variant="danger" className="mb-3">
              {actionError}
            </Alert>
          ) : null}

          {invitationsQuery.isLoading ? (
            <LoadingState label="Checking pending invitations..." />
          ) : invitationsQuery.isError ? (
            <ErrorState
              message={describeError(invitationsQuery.error)}
              onRetry={() => void invitationsQuery.refetch()}
            />
          ) : invitations.length === 0 ? (
            <Alert variant="info">
              No pending invitations found. Ask an organization owner to invite your registered email, then refresh.
            </Alert>
          ) : (
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>Organization</TableHead>
                  <TableHead>Status</TableHead>
                  <TableHead>Expires</TableHead>
                  <TableHead className="text-right">Action</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {invitations.map((invitation) => {
                  const isAcceptingThis = acceptingId === invitation.invitationId;
                  return (
                    <TableRow key={invitation.invitationId}>
                      <TableCell>
                        <CopyableId value={invitation.tenantId} />
                      </TableCell>
                      <TableCell>
                        <Lozenge tone={statusTone(invitation.status)}>
                          {formatStatusLabel(invitation.status)}
                        </Lozenge>
                      </TableCell>
                      <TableCell className="text-[var(--text-secondary)]">
                        {formatDateTime(invitation.expiresAt)}
                      </TableCell>
                      <TableCell className="text-right">
                        <Button
                          variant="primary"
                          size="sm"
                          disabled={acceptMutation.isPending}
                          onClick={() => acceptMutation.mutate(invitation.invitationId)}
                        >
                          {isAcceptingThis ? "Accepting..." : "Accept Invitation"}
                        </Button>
                      </TableCell>
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          )}
        </Card>
      ) : null}
    </div>
  );
}
