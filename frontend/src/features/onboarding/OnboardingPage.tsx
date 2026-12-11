import * as React from "react";
import { useMutation, useQuery, useQueryClient, type UseQueryResult } from "@tanstack/react-query";
import { Check, RefreshCw } from "lucide-react";
import { Link, useNavigate } from "react-router-dom";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { ApiProblemError, describeError } from "@/api/client/problem";
import { queryKeys } from "@/api/queryKeys";
import {
  acceptInvitation,
  listOwnInvitations,
  type TenantInvitation,
} from "@/api/tenantAdminApi";
import {
  listOwnTenantProvisioningRequests,
  submitTenantProvisioningRequest,
  type TenantProvisioningRequestInput,
  type TenantProvisioningRequestPage,
} from "@/api/tenantProvisioningApi";
import { resolveHomeRoute, useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Textarea } from "@/components/ui/textarea";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { formatDateTime, formatStatusLabel, statusTone } from "@/lib/format";

const provisioningRequestsKey = (identityId: string) => ["tenantProvisioningRequests", identityId] as const;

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
  const requestsKey = provisioningRequestsKey(accessContext?.identityId ?? "");
  const requests = useQuery({
    queryKey: requestsKey,
    queryFn: ({ signal }) => listOwnTenantProvisioningRequests(signal),
    enabled: Boolean(accessContext),
  });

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
        queryClient.invalidateQueries({ queryKey: requestsKey }),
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
  const hasApprovedRequest = requests.data?.items.some(({ status }) => status === "APPROVED");
  const organizationStatus = hasTenant
    ? "Assigned — awaiting workspace role"
    : hasApprovedRequest ? "Organization setup is pending" : "Waiting for invitation";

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

        <div className="mt-4 grid grid-cols-1 gap-2.5 sm:grid-cols-3">
          <div className="flex items-center gap-2 rounded-[4px] border border-[var(--success-border)] bg-[var(--success-bg)] px-3 py-2 text-xs font-medium text-[var(--success-text)]">
            <Check className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>1. Account active</span>
          </div>
          <div
            className={
              hasTenant
                ? "flex items-center gap-2 rounded-[4px] border border-[var(--success-border)] bg-[var(--success-bg)] px-3 py-2 text-xs font-medium text-[var(--success-text)]"
                : "flex items-center gap-2 rounded-[4px] border border-[var(--accent-border)] bg-[var(--accent-tint)] px-3 py-2 text-xs font-semibold text-[var(--accent-hover)]"
            }
          >
            <span>2. Organization access</span>
          </div>
          <div
            className={
              hasTenant
                ? "flex items-center gap-2 rounded-[4px] border border-[var(--accent-border)] bg-[var(--accent-tint)] px-3 py-2 text-xs font-semibold text-[var(--accent-hover)]"
                : "flex items-center gap-2 rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-3 py-2 text-xs text-[var(--text-secondary)]"
            }
          >
            <span>3. Workspace assigned</span>
          </div>
        </div>

        <div className="mt-4 grid grid-cols-1 gap-3 sm:grid-cols-3">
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
              Signed-in Email
            </div>
            <div className="font-mono-meta break-all text-[var(--text-primary)]">
              {accessContext.email ?? "Verified account"}
            </div>
          </div>
          <div className="rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-3.5 py-3">
            <div className="mb-1 text-[11px] font-semibold uppercase text-[var(--text-muted)]">
              Organization Status
            </div>
            <div className="text-[13px] font-medium text-[var(--text-primary)]">
              {organizationStatus}
            </div>
          </div>
        </div>

        <div className="mt-4 flex flex-wrap gap-2 border-t border-[var(--border-hairline)] pt-3">
          <Link
            to="/account/security"
            className="text-xs font-medium text-[var(--accent-primary)] hover:underline"
          >
            Manage sign-in providers
          </Link>
          <span aria-hidden="true" className="text-xs text-[var(--text-muted)]">&middot;</span>
          <Link
            to="/account/requests"
            className="text-xs font-medium text-[var(--accent-primary)] hover:underline"
          >
            Open Identity Hub requests
          </Link>
        </div>
      </Card>

      <TenantProvisioningPanel key={accessContext.identityId} identityId={accessContext.identityId}
        requests={requests}
        canRequest={!hasTenant && !accessContext.platformAuthority?.roles.includes("PLATFORM_ADMIN")} />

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


function TenantProvisioningPanel({ identityId, canRequest, requests }: {
  identityId: string;
  canRequest: boolean;
  requests: UseQueryResult<TenantProvisioningRequestPage>;
}) {
  const queryClient = useQueryClient();
  const queryKey = provisioningRequestsKey(identityId);
  const [organizationName, setOrganizationName] = React.useState("");
  const [purpose, setPurpose] = React.useState("");
  const [submitError, setSubmitError] = React.useState<string | null>(null);
  const attempt = React.useRef<{
    input: TenantProvisioningRequestInput;
    key: string;
    previousLatestId?: string;
  } | null>(null);
  const latest = requests.data?.items[0];

  const submission = useMutation({
    mutationFn: (input: TenantProvisioningRequestInput) => {
      const rejectedSinceAttempt = latest?.status === "REJECTED"
        && latest.requestId !== attempt.current?.previousLatestId;
      if (attempt.current?.input.organizationName !== input.organizationName
          || attempt.current?.input.purpose !== input.purpose || rejectedSinceAttempt) {
        attempt.current = { input, key: createIdempotencyKey(), previousLatestId: latest?.requestId };
      }
      return submitTenantProvisioningRequest(input, attempt.current.key);
    },
    onMutate: () => setSubmitError(null),
    onSuccess: async () => {
      attempt.current = null;
      await queryClient.invalidateQueries({ queryKey });
    },
    onError: async (error) => {
      if (error instanceof ApiProblemError && error.code === "TENANT_PROVISIONING_REQUEST_ALREADY_OPEN") {
        setSubmitError("You already have an open tenant provisioning request.");
        await queryClient.invalidateQueries({ queryKey });
        return;
      }
      if (error instanceof ApiProblemError && error.code === "ACTIVE_TENANT_MEMBERSHIP_EXISTS") {
        setSubmitError("You already belong to an organization.");
        return;
      }
      setSubmitError(describeError(error));
    },
  });

  const items = requests.data?.items ?? [];
  const open = items.some(({ status }) => status === "PENDING" || status === "APPROVED");
  const name = organizationName.trim();
  const reason = purpose.trim();
  const canSubmit = canRequest && !open && !submission.isPending
    && name.length > 0 && name.length <= 255 && reason.length <= 500;

  if (!canRequest && requests.isSuccess && items.length === 0) return null;

  return (
    <Card className="p-6">
      <h2 className="text-sm font-semibold text-[var(--text-primary)]">Your organization requests</h2>
      {submitError ? <Alert variant="danger" className="mt-3">{submitError}</Alert> : null}
      {requests.isLoading ? (
        <LoadingState label="Loading your requests..." />
      ) : requests.isError ? (
        <ErrorState message={describeError(requests.error)} onRetry={() => void requests.refetch()} />
      ) : (
        <>
          {items.length > 0 ? (
            <ul className="my-3 space-y-2">
              {items.map((request) => (
                <li key={request.requestId} className="flex flex-wrap items-center gap-2 text-[13px]">
                  <span>{request.organizationName}</span>
                  <Lozenge tone={statusTone(request.status)}>{formatStatusLabel(request.status)}</Lozenge>
                  <span className="text-[var(--text-secondary)]">{formatDateTime(request.createdAt)}</span>
                </li>
              ))}
            </ul>
          ) : null}
          {open ? <Alert variant="info">{items.some(request => request.status === "APPROVED")
            ? "Approved. Organization setup is pending."
            : "You already have an open request."}</Alert> : null}
          {canRequest && !open ? (
            <form className="mt-3 max-w-xl space-y-3" onSubmit={(event) => {
              event.preventDefault();
              if (canSubmit) submission.mutate({ organizationName: name, purpose: reason || null });
            }}>
              <label className="block space-y-1 text-[13px]">
                <span>Organization name</span>
                <Input required maxLength={255} value={organizationName} disabled={submission.isPending}
                  onChange={(event) => setOrganizationName(event.target.value)} />
              </label>
              <label className="block space-y-1 text-[13px]">
                <span>Purpose (optional)</span>
                <Textarea maxLength={500} value={purpose} disabled={submission.isPending}
                  onChange={(event) => setPurpose(event.target.value)} />
              </label>
              <Button type="submit" variant="primary" size="sm" disabled={!canSubmit}>
                {submission.isPending ? "Submitting..." : "Request an organization"}
              </Button>
            </form>
          ) : null}
        </>
      )}
    </Card>
  );
}
