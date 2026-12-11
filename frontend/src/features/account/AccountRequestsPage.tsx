import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Building2, Check, Mail, RefreshCw } from "lucide-react";
import { Link, useNavigate } from "react-router-dom";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { ApiProblemError, describeError } from "@/api/client/problem";
import { queryKeys } from "@/api/queryKeys";
import { acceptInvitation, listOwnInvitations } from "@/api/tenantAdminApi";
import {
  listOwnTenantProvisioningRequests,
  submitTenantProvisioningRequest,
  type TenantProvisioningRequestInput,
} from "@/api/tenantProvisioningApi";
import { resolveHomeRoute, useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { Textarea } from "@/components/ui/textarea";
import { formatDateTime, formatStatusLabel, statusTone } from "@/lib/format";

const provisioningRequestsKey = (identityId: string) =>
  ["tenantProvisioningRequests", identityId] as const;

/**
 * Identity Hub onboarding, pending invitations, and organization provisioning requests view.
 */
export function AccountRequestsPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { accessContext, refreshAccessContext, isRefreshingContext } = useAuth();
  const hasTenant = Boolean(accessContext?.tenantId);
  const identityId = accessContext?.identityId ?? "";
  const isTenantOwner = Boolean(accessContext?.tenantRoles.includes("TENANT_OWNER"));
  const workspaceGrants = accessContext?.workspaceGrants ?? [];
  const needsSetup = !hasTenant || (!isTenantOwner && workspaceGrants.length === 0);
  const canRequest =
    !hasTenant && !accessContext?.platformAuthority?.roles.includes("PLATFORM_ADMIN");
  const requestsKey = provisioningRequestsKey(identityId);

  const [refreshError, setRefreshError] = React.useState<string | null>(null);
  const [inviteError, setInviteError] = React.useState<string | null>(null);
  const [inviteNotice, setInviteNotice] = React.useState<string | null>(null);
  const [acceptingId, setAcceptingId] = React.useState<string | null>(null);
  const [organizationName, setOrganizationName] = React.useState("");
  const [purpose, setPurpose] = React.useState("");
  const [requestError, setRequestError] = React.useState<string | null>(null);
  const attempt = React.useRef<{
    input: TenantProvisioningRequestInput;
    key: string;
    previousLatestId?: string;
  } | null>(null);

  const invitationsQuery = useQuery({
    queryKey: queryKeys.ownInvitations,
    queryFn: listOwnInvitations,
    enabled: Boolean(accessContext) && !hasTenant,
  });

  const requestsQuery = useQuery({
    queryKey: requestsKey,
    queryFn: ({ signal }) => listOwnTenantProvisioningRequests(signal),
    enabled: Boolean(accessContext),
  });

  const acceptMutation = useMutation({
    mutationFn: (invitationId: string) => acceptInvitation(invitationId),
    onMutate: (invitationId) => {
      setInviteError(null);
      setInviteNotice(null);
      setAcceptingId(invitationId);
    },
    onSuccess: async () => {
      await queryClient.invalidateQueries({ queryKey: queryKeys.ownInvitations });
      const updated = await refreshAccessContext();
      if (updated) {
        const nextRoute = resolveHomeRoute(updated);
        if (nextRoute !== "/account/requests") {
          navigate(nextRoute, { replace: true });
          return;
        }
      }
      setInviteNotice("Invitation accepted. Waiting for an owner to assign your workspace.");
    },
    onError: async (error) => {
      setInviteError(describeError(error));
      if (error instanceof ApiProblemError && (error.status === 403 || error.status === 409)) {
        await queryClient.invalidateQueries({ queryKey: queryKeys.ownInvitations });
      }
    },
    onSettled: () => setAcceptingId(null),
  });

  const latest = requestsQuery.data?.items[0];
  const submitMutation = useMutation({
    mutationFn: (input: TenantProvisioningRequestInput) => {
      const rejectedSinceAttempt =
        latest?.status === "REJECTED" && latest.requestId !== attempt.current?.previousLatestId;
      if (
        attempt.current?.input.organizationName !== input.organizationName ||
        attempt.current?.input.purpose !== input.purpose ||
        rejectedSinceAttempt
      ) {
        attempt.current = { input, key: createIdempotencyKey(), previousLatestId: latest?.requestId };
      }
      return submitTenantProvisioningRequest(input, attempt.current.key);
    },
    onMutate: () => setRequestError(null),
    onSuccess: async () => {
      attempt.current = null;
      await queryClient.invalidateQueries({ queryKey: requestsKey });
    },
    onError: async (error) => {
      if (error instanceof ApiProblemError && error.code === "TENANT_PROVISIONING_REQUEST_ALREADY_OPEN") {
        setRequestError("You already have an open organization request.");
        await queryClient.invalidateQueries({ queryKey: requestsKey });
        return;
      }
      if (error instanceof ApiProblemError && error.code === "ACTIVE_TENANT_MEMBERSHIP_EXISTS") {
        setRequestError("You already belong to an organization.");
        return;
      }
      setRequestError(describeError(error));
    },
  });

  if (!accessContext) {
    return null;
  }

  const handleRefresh = async () => {
    setRefreshError(null);
    setInviteError(null);
    try {
      const [updated] = await Promise.all([
        refreshAccessContext(),
        !hasTenant ? invitationsQuery.refetch() : Promise.resolve(null),
        queryClient.invalidateQueries({ queryKey: requestsKey }),
      ]);
      if (updated) {
        const nextRoute = resolveHomeRoute(updated);
        if (nextRoute !== "/account/requests") {
          navigate(nextRoute, { replace: true });
        }
      }
    } catch (error) {
      setRefreshError(describeError(error));
    }
  };

  const invitations = invitationsQuery.data ?? [];
  const requests = requestsQuery.data?.items ?? [];
  const hasApprovedRequest = requests.some(({ status }) => status === "APPROVED");
  const hasOpenRequest = requests.some(({ status }) => status === "PENDING" || status === "APPROVED");
  const organizationStatus = hasTenant
    ? "Assigned — awaiting workspace role"
    : hasApprovedRequest
      ? "Organization setup is pending"
      : "Waiting for invitation";

  const trimmedName = organizationName.trim();
  const trimmedPurpose = purpose.trim();
  const canSubmit =
    canRequest &&
    !hasOpenRequest &&
    !submitMutation.isPending &&
    trimmedName.length > 0 &&
    trimmedName.length <= 255 &&
    trimmedPurpose.length <= 500;

  const isRefreshingAll =
    isRefreshingContext || invitationsQuery.isFetching || requestsQuery.isFetching;

  const showRequestsCard = canRequest || !requestsQuery.isSuccess || requests.length > 0;

  return (
    <div className="space-y-5">
      <div className="flex flex-col justify-between gap-3 border-b border-[var(--border-hairline)] pb-4 sm:flex-row sm:items-start">
        <div>
          <h1 className="text-xl font-semibold tracking-tight text-[var(--text-primary)]">
            Invitations &amp; Requests
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Accept organization invitations, check setup progress, or request a new organization.
          </p>
        </div>

        <Button
          size="sm"
          variant={needsSetup ? "primary" : "default"}
          onClick={() => void handleRefresh()}
          disabled={isRefreshingAll}
        >
          <RefreshCw
            className={isRefreshingAll ? "h-3.5 w-3.5 animate-spin" : "h-3.5 w-3.5"}
            aria-hidden="true"
          />
          {isRefreshingContext ? "Refreshing..." : "Refresh status"}
        </Button>
      </div>

      {refreshError ? <Alert variant="danger">{refreshError}</Alert> : null}
      {inviteNotice ? <Alert variant="success">{inviteNotice}</Alert> : null}

      {needsSetup ? (
        <Card>
          <CardHeader className="flex-row flex-wrap items-start justify-between gap-3">
            <div>
              <Lozenge tone={hasApprovedRequest ? "accent" : "pending"}>
                {hasApprovedRequest ? "Approved — Pending Setup" : "Pending Setup"}
              </Lozenge>
              <CardTitle className="mt-2 text-base">
                {hasTenant ? "Waiting for workspace access" : "You're not in an organization yet"}
              </CardTitle>
              <CardDescription className="mt-1 max-w-[560px]">
                {hasTenant
                  ? "Your account belongs to an organization, but you have not been assigned to a workspace yet."
                  : "Your account is active. Accept a pending invitation below, request a new organization, or ask an owner to invite your email."}
              </CardDescription>
            </div>

            <div className="flex flex-wrap items-center gap-3 text-xs font-medium">
              <Link
                to="/account/security"
                className="text-[var(--accent-primary)] hover:underline"
              >
                Manage sign-in
              </Link>
              <span aria-hidden="true" className="text-[var(--text-muted)]">
                &middot;
              </span>
              <Link to="/account" className="text-[var(--accent-primary)] hover:underline">
                Profile
              </Link>
            </div>
          </CardHeader>

          <CardContent className="space-y-4">
            <div className="grid grid-cols-1 gap-2.5 sm:grid-cols-3">
              <div className="flex items-center gap-2 rounded-[4px] border border-[var(--success-border)] bg-[var(--success-bg)] px-3.5 py-2.5 text-xs font-medium text-[var(--success-text)]">
                <Check className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                <span>1. Account active</span>
              </div>
              <div
                className={
                  hasTenant
                    ? "flex items-center gap-2 rounded-[4px] border border-[var(--success-border)] bg-[var(--success-bg)] px-3.5 py-2.5 text-xs font-medium text-[var(--success-text)]"
                    : "flex items-center gap-2 rounded-[4px] border border-[var(--accent-border)] bg-[var(--accent-tint)] px-3.5 py-2.5 text-xs font-semibold text-[var(--accent-hover)]"
                }
              >
                {hasTenant ? <Check className="h-3.5 w-3.5 shrink-0" aria-hidden="true" /> : null}
                <span>2. Organization access</span>
              </div>
              <div
                className={
                  hasTenant
                    ? "flex items-center gap-2 rounded-[4px] border border-[var(--accent-border)] bg-[var(--accent-tint)] px-3.5 py-2.5 text-xs font-semibold text-[var(--accent-hover)]"
                    : "flex items-center gap-2 rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-3.5 py-2.5 text-xs text-[var(--text-secondary)]"
                }
              >
                <span>3. Workspace assigned</span>
              </div>
            </div>

            <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
              <div className="rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-4 py-3">
                <div className="mb-1 text-[11px] font-semibold uppercase tracking-[0.03em] text-[var(--text-muted)]">
                  Signed-in Email
                </div>
                <div className="font-mono-meta break-all text-[var(--text-primary)]">
                  {accessContext.email ?? "Verified account"}
                </div>
              </div>
              <div className="rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-4 py-3">
                <div className="mb-1 text-[11px] font-semibold uppercase tracking-[0.03em] text-[var(--text-muted)]">
                  Account ID
                </div>
                <CopyableId
                  value={accessContext.identityId}
                  full
                  className="max-w-full [&>span]:min-w-0 [&>span]:break-all"
                />
              </div>
              <div className="rounded-[4px] border border-[var(--border-default)] bg-[var(--bg-canvas)] px-4 py-3">
                <div className="mb-1 text-[11px] font-semibold uppercase tracking-[0.03em] text-[var(--text-muted)]">
                  Organization Status
                </div>
                <div className="text-[13px] font-medium text-[var(--text-primary)]">
                  {organizationStatus}
                </div>
              </div>
            </div>
          </CardContent>
        </Card>
      ) : (
        <Alert variant="info">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <span>
              Your account currently belongs to{" "}
              <strong>{accessContext.tenantName?.trim() || "an organization"}</strong>.
            </span>
            {isTenantOwner ? (
              <Link to="/admin" className="text-xs font-semibold text-[var(--accent-primary)] hover:underline">
                Open Admin Console
              </Link>
            ) : workspaceGrants[0] ? (
              <Link
                to={`/workspaces/${workspaceGrants[0].workspaceId}`}
                className="text-xs font-semibold text-[var(--accent-primary)] hover:underline"
              >
                Open Workspace
              </Link>
            ) : null}
          </div>
        </Alert>
      )}

      {!hasTenant ? (
        <Card>
          <CardHeader className="flex-row flex-wrap items-center justify-between gap-3">
            <div>
              <CardTitle className="flex items-center gap-2 text-sm">
                <Mail className="h-4 w-4 text-[var(--accent-primary)]" aria-hidden="true" />
                Pending Invitations
              </CardTitle>
              <CardDescription className="mt-0.5 text-xs">
                Invitations sent to {accessContext.email ?? "your registered email"} appear here.
              </CardDescription>
            </div>
            <Lozenge tone={invitations.length > 0 ? "accent" : "neutral"}>
              {invitations.length} {invitations.length === 1 ? "invitation" : "invitations"}
            </Lozenge>
          </CardHeader>

          <CardContent className="space-y-4">
            {inviteError ? <Alert variant="danger">{inviteError}</Alert> : null}

            {invitationsQuery.isLoading ? (
              <LoadingState label="Checking pending invitations..." />
            ) : invitationsQuery.isError ? (
              <ErrorState
                message={describeError(invitationsQuery.error)}
                onRetry={() => void invitationsQuery.refetch()}
              />
            ) : invitations.length === 0 ? (
              <EmptyState
                title="No pending invitations"
                description={`Ask an organization owner to invite ${accessContext.email ?? "your registered email"}, then click Refresh status.`}
              />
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
                  {invitations.map((invitation) => (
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
                          size="sm"
                          variant="primary"
                          disabled={acceptMutation.isPending}
                          onClick={() => acceptMutation.mutate(invitation.invitationId)}
                        >
                          {acceptingId === invitation.invitationId ? "Accepting..." : "Accept Invitation"}
                        </Button>
                      </TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            )}
          </CardContent>
        </Card>
      ) : null}

      {showRequestsCard ? (
        <Card>
          <CardHeader className="flex-row flex-wrap items-center justify-between gap-3">
            <div>
              <CardTitle className="flex items-center gap-2 text-sm">
                <Building2 className="h-4 w-4 text-[var(--accent-primary)]" aria-hidden="true" />
                Organization Requests
              </CardTitle>
              <CardDescription className="mt-0.5 text-xs">
                Request a new organization workspace if you are setting up LivingDocs for a team.
              </CardDescription>
            </div>
            <Lozenge tone={hasOpenRequest ? "accent" : "neutral"}>
              {requests.length} {requests.length === 1 ? "request" : "requests"}
            </Lozenge>
          </CardHeader>

          <CardContent className="space-y-4">
            {requestError ? <Alert variant="danger">{requestError}</Alert> : null}

            {requestsQuery.isLoading ? (
              <LoadingState label="Loading your requests..." />
            ) : requestsQuery.isError ? (
              <ErrorState
                message={describeError(requestsQuery.error)}
                onRetry={() => void requestsQuery.refetch()}
              />
            ) : (
              <>
                {requests.length > 0 ? (
                  <Table>
                    <TableHeader>
                      <TableRow>
                        <TableHead>Organization Name</TableHead>
                        <TableHead>Purpose</TableHead>
                        <TableHead>Status</TableHead>
                        <TableHead>Submitted</TableHead>
                      </TableRow>
                    </TableHeader>
                    <TableBody>
                      {requests.map((request) => (
                        <TableRow key={request.requestId}>
                          <TableCell className="font-medium text-[var(--text-primary)]">
                            {request.organizationName}
                          </TableCell>
                          <TableCell className="text-xs text-[var(--text-secondary)]">
                            {request.purpose || "—"}
                          </TableCell>
                          <TableCell>
                            <Lozenge tone={statusTone(request.status)}>
                              {formatStatusLabel(request.status)}
                            </Lozenge>
                          </TableCell>
                          <TableCell className="text-[var(--text-secondary)]">
                            {formatDateTime(request.createdAt)}
                          </TableCell>
                        </TableRow>
                      ))}
                    </TableBody>
                  </Table>
                ) : (
                  <p className="text-xs text-[var(--text-secondary)]">
                    No organization requests submitted yet.
                  </p>
                )}

                {hasOpenRequest ? (
                  <Alert variant="info">
                    {hasApprovedRequest
                      ? "Approved. Organization setup is pending."
                      : "You already have an open request."}
                  </Alert>
                ) : null}

                {canRequest && !hasOpenRequest ? (
                  <form
                    className="rounded-[6px] border border-[var(--border-hairline)] bg-[var(--bg-canvas)] p-5"
                    onSubmit={(event) => {
                      event.preventDefault();
                      if (canSubmit) {
                        submitMutation.mutate({
                          organizationName: trimmedName,
                          purpose: trimmedPurpose || null,
                        });
                      }
                    }}
                  >
                    <div className="max-w-xl space-y-4">
                      <div>
                        <h3 className="text-sm font-semibold text-[var(--text-primary)]">
                          Request a New Organization
                        </h3>
                        <p className="mt-0.5 text-xs text-[var(--text-secondary)]">
                          A Platform Administrator reviews organization requests before provisioning access.
                        </p>
                      </div>

                      <div className="space-y-1.5">
                        <Label htmlFor="req-org-name">Organization name</Label>
                        <Input
                          id="req-org-name"
                          required
                          maxLength={255}
                          placeholder="e.g. Acme Engineering"
                          value={organizationName}
                          onChange={(event) => setOrganizationName(event.target.value)}
                          disabled={submitMutation.isPending}
                        />
                      </div>

                      <div className="space-y-1.5">
                        <div className="flex items-center justify-between">
                          <Label htmlFor="req-org-purpose">Purpose (optional)</Label>
                          <span className="text-[11px] tabular-nums text-[var(--text-muted)]">
                            {trimmedPurpose.length}/500
                          </span>
                        </div>
                        <Textarea
                          id="req-org-purpose"
                          maxLength={500}
                          placeholder="Describe the team or repositories you plan to onboard..."
                          value={purpose}
                          onChange={(event) => setPurpose(event.target.value)}
                          disabled={submitMutation.isPending}
                        />
                      </div>

                      <Button
                        type="submit"
                        size="sm"
                        variant="primary"
                        disabled={!canSubmit}
                      >
                        {submitMutation.isPending ? "Submitting..." : "Request an organization"}
                      </Button>
                    </div>
                  </form>
                ) : null}
              </>
            )}
          </CardContent>
        </Card>
      ) : null}
    </div>
  );
}
