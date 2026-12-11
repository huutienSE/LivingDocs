import * as React from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useNavigate } from "react-router-dom";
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
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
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
 * Identity Hub invitations and organization provisioning requests manager.
 */
export function AccountRequestsPage() {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const { accessContext, refreshAccessContext } = useAuth();
  const hasTenant = Boolean(accessContext?.tenantId);
  const identityId = accessContext?.identityId ?? "";
  const canRequest =
    !hasTenant && !accessContext?.platformAuthority?.roles.includes("PLATFORM_ADMIN");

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
    queryKey: provisioningRequestsKey(identityId),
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
        if (nextRoute !== "/onboarding" && !nextRoute.startsWith("/account")) {
          navigate(nextRoute, { replace: true });
          return;
        }
      }
      setInviteNotice("Invitation accepted. Access context updated.");
    },
    onError: (error) => setInviteError(describeError(error)),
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
      setOrganizationName("");
      setPurpose("");
      await queryClient.invalidateQueries({ queryKey: provisioningRequestsKey(identityId) });
    },
    onError: (error) => {
      if (error instanceof ApiProblemError && error.code === "TENANT_PROVISIONING_REQUEST_ALREADY_OPEN") {
        setRequestError("You already have an open organization request.");
        return;
      }
      setRequestError(describeError(error));
    },
  });

  const invitations = invitationsQuery.data ?? [];
  const requests = requestsQuery.data?.items ?? [];
  const hasOpenRequest = requests.some(({ status }) => status === "PENDING" || status === "APPROVED");

  return (
    <div className="space-y-4">
      <div className="border-b border-[var(--border-hairline)] pb-3.5">
        <h1 className="text-xl font-semibold tracking-tight text-[var(--text-primary)]">
          Invitations &amp; Organization Requests
        </h1>
        <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
          Accept pending organization invitations or request provisioning for a new organization.
        </p>
      </div>

      {!hasTenant ? (
        <Card className="p-5">
          <h2 className="mb-2 text-sm font-semibold text-[var(--text-primary)]">
            Pending Invitations
          </h2>
          {inviteError ? <Alert variant="danger" className="mb-3">{inviteError}</Alert> : null}
          {inviteNotice ? <Alert variant="success" className="mb-3">{inviteNotice}</Alert> : null}
          {invitationsQuery.isLoading ? (
            <LoadingState label="Checking pending invitations..." />
          ) : invitationsQuery.isError ? (
            <ErrorState
              message={describeError(invitationsQuery.error)}
              onRetry={() => void invitationsQuery.refetch()}
            />
          ) : invitations.length === 0 ? (
            <Alert variant="info">
              No pending invitations found for {accessContext?.email ?? "your email"}.
            </Alert>
          ) : (
            <div className="overflow-x-auto">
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
                      <TableCell><CopyableId value={invitation.tenantId} /></TableCell>
                      <TableCell>
                        <Lozenge tone={statusTone(invitation.status)}>
                          {formatStatusLabel(invitation.status)}
                        </Lozenge>
                      </TableCell>
                      <TableCell>{formatDateTime(invitation.expiresAt)}</TableCell>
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
            </div>
          )}
        </Card>
      ) : (
        <Alert variant="info">
          Your account currently belongs to{" "}
          <strong>{accessContext?.tenantName?.trim() || "an organization"}</strong>.
        </Alert>
      )}

      <Card className="p-5">
        <h2 className="mb-3 text-sm font-semibold text-[var(--text-primary)]">
          Organization Provisioning Requests
        </h2>
        {requestError ? <Alert variant="danger" className="mb-3">{requestError}</Alert> : null}
        {requestsQuery.isLoading ? (
          <LoadingState label="Loading your requests..." />
        ) : requestsQuery.isError ? (
          <ErrorState
            message={describeError(requestsQuery.error)}
            onRetry={() => void requestsQuery.refetch()}
          />
        ) : (
          <div className="space-y-4">
            {requests.length > 0 ? (
              <div className="overflow-x-auto">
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
                        <TableCell className="font-medium">{request.organizationName}</TableCell>
                        <TableCell className="text-xs text-[var(--text-secondary)]">
                          {request.purpose || "—"}
                        </TableCell>
                        <TableCell>
                          <Lozenge tone={statusTone(request.status)}>
                            {formatStatusLabel(request.status)}
                          </Lozenge>
                        </TableCell>
                        <TableCell>{formatDateTime(request.createdAt)}</TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              </div>
            ) : (
              <p className="text-xs text-[var(--text-secondary)]">No organization requests submitted yet.</p>
            )}

            {canRequest && !hasOpenRequest ? (
              <form
                className="max-w-xl space-y-3 border-t border-[var(--border-hairline)] pt-4"
                onSubmit={(event) => {
                  event.preventDefault();
                  const trimmed = organizationName.trim();
                  if (!trimmed) {
                    setRequestError("Organization name is required.");
                    return;
                  }
                  submitMutation.mutate({
                    organizationName: trimmed,
                    purpose: purpose.trim() || null,
                  });
                }}
              >
                <h3 className="text-[13px] font-semibold text-[var(--text-primary)]">
                  Request a New Organization
                </h3>
                <div className="space-y-1">
                  <Label htmlFor="req-org-name">Organization name</Label>
                  <Input
                    id="req-org-name"
                    required
                    maxLength={255}
                    value={organizationName}
                    onChange={(event) => setOrganizationName(event.target.value)}
                    disabled={submitMutation.isPending}
                  />
                </div>
                <div className="space-y-1">
                  <Label htmlFor="req-org-purpose">Purpose (optional)</Label>
                  <Textarea
                    id="req-org-purpose"
                    maxLength={500}
                    value={purpose}
                    onChange={(event) => setPurpose(event.target.value)}
                    disabled={submitMutation.isPending}
                  />
                </div>
                <Button type="submit" size="sm" variant="primary" disabled={submitMutation.isPending}>
                  {submitMutation.isPending ? "Submitting..." : "Submit Organization Request"}
                </Button>
              </form>
            ) : null}
          </div>
        )}
      </Card>
    </div>
  );
}
