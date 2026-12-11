import * as React from "react";
import { zodResolver } from "@hookform/resolvers/zod";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { MailPlus, RefreshCw } from "lucide-react";
import { useForm } from "react-hook-form";
import { describeError } from "@/api/client/problem";
import { collectOwnerPages } from "@/api/client/ownerPages";
import { isAuthzErrorRequiringRefresh, queryKeys } from "@/api/queryKeys";
import {
  cancelTenantInvitation,
  inviteTenantMember,
  listOwnerInvitations,
  listTenantMembers,
  revokeTenantMember,
  type TenantMembership,
  type OwnerInvitation,
} from "@/api/tenantAdminApi";
import { useAuth } from "@/auth/AuthProvider";
import { CopyableId } from "@/components/shared/CopyableId";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Dialog } from "@/components/ui/dialog";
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
import { emailActionSchema, type EmailActionFormValues } from "@/features/admin/members/schemas";
import { formatDateTime, formatMemberLabel, formatStatusLabel, statusTone } from "@/lib/format";

function invitationStatus(invitation: OwnerInvitation): string {
  return invitation.status === "PENDING" && Date.parse(invitation.expiresAt) <= Date.now()
    ? "EXPIRED"
    : invitation.status;
}

/**
 * Organization member management console supporting invitations, cancellation, and membership removal.
 */
export function AdminMembersPage() {
  const queryClient = useQueryClient();
  const { accessContext, refreshAccessContext } = useAuth();
  const tenantId = accessContext?.tenantId ?? "";

  const [inviteOpen, setInviteOpen] = React.useState(false);
  const [inviteError, setInviteError] = React.useState<string | null>(null);
  const [invitationToCancel, setInvitationToCancel] = React.useState<OwnerInvitation | null>(null);
  const [memberToRevoke, setMemberToRevoke] = React.useState<TenantMembership | null>(null);
  const [receiptNotice, setReceiptNotice] = React.useState<string | null>(null);
  const [actionError, setActionError] = React.useState<string | null>(null);

  const membersQuery = useQuery({
    queryKey: queryKeys.tenantMembers(tenantId),
    queryFn: () => listTenantMembers(tenantId),
    enabled: Boolean(tenantId),
  });
  const invitationsQuery = useQuery({
    queryKey: queryKeys.ownerInvitations(tenantId),
    queryFn: ({ signal }) => collectOwnerPages(
      (page, size) => listOwnerInvitations(tenantId, page, size, signal),
      (invitation) => invitation.invitationId,
    ),
    enabled: Boolean(tenantId),
  });

  const inviteForm = useForm<EmailActionFormValues>({
    resolver: zodResolver(emailActionSchema),
    defaultValues: { email: "" },
  });

  const inviteMutation = useMutation({
    mutationFn: (values: EmailActionFormValues) => inviteTenantMember(tenantId, values.email),
    onMutate: () => {
      setInviteError(null);
      setActionError(null);
      setReceiptNotice(null);
    },
    onSuccess: () => {
      setInviteOpen(false);
      inviteForm.reset();
      setReceiptNotice(
        "Invitation request submitted. If an active account matches that email, a pending invitation is now visible on their Invitations & Requests page.",
      );
      return queryClient.invalidateQueries({ queryKey: queryKeys.ownerInvitations(tenantId) });
    },
    onError: async (error) => {
      setInviteError(describeError(error));
      if (isAuthzErrorRequiringRefresh(error)) {
        await refreshAccessContext();
      }
    },
  });

  const cancelMutation = useMutation({
    mutationFn: (email: string) => cancelTenantInvitation(tenantId, email),
    onMutate: () => {
      setActionError(null);
      setReceiptNotice(null);
    },
    onSuccess: () => {
      setInvitationToCancel(null);
      setReceiptNotice(
        "Cancellation request submitted. Any pending invitation for that email has been cancelled.",
      );
      return queryClient.invalidateQueries({ queryKey: queryKeys.ownerInvitations(tenantId) });
    },
    onError: async (error) => {
      setInvitationToCancel(null);
      setActionError(describeError(error));
      if (isAuthzErrorRequiringRefresh(error)) {
        await refreshAccessContext();
      }
    },
  });

  const revokeMutation = useMutation({
    mutationFn: (membershipId: string) => revokeTenantMember(tenantId, membershipId),
    onMutate: () => {
      setActionError(null);
      setReceiptNotice(null);
    },
    onSuccess: async () => {
      setMemberToRevoke(null);
      await Promise.all([
        queryClient.invalidateQueries({ queryKey: queryKeys.tenantMembers(tenantId) }),
        refreshAccessContext(),
      ]);
      setReceiptNotice("Member access removed from the organization.");
    },
    onError: async (error) => {
      setMemberToRevoke(null);
      if (isAuthzErrorRequiringRefresh(error)) {
        await refreshAccessContext();
      }
      await queryClient.invalidateQueries({ queryKey: queryKeys.tenantMembers(tenantId) });
      setActionError(describeError(error));
    },
  });

  if (!accessContext || !tenantId) {
    return null;
  }

  const members = membersQuery.data ?? [];

  return (
    <div>
      <div className="mb-4 flex flex-col justify-between gap-3 border-b border-[var(--border-hairline)] pb-3.5 sm:flex-row sm:items-start">
        <div>
          <h1 className="text-lg font-semibold tracking-[-0.01em] text-[var(--text-primary)]">
            Members
          </h1>
          <p className="mt-1 text-[13px] text-[var(--text-secondary)]">
            Invite people to your organization and manage active memberships.
          </p>
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <Button
            size="sm"
            onClick={() => void Promise.all([membersQuery.refetch(), invitationsQuery.refetch()])}
            disabled={membersQuery.isFetching || invitationsQuery.isFetching}
          >
            <RefreshCw
              className={membersQuery.isFetching || invitationsQuery.isFetching ? "h-3.5 w-3.5 animate-spin" : "h-3.5 w-3.5"}
              aria-hidden="true"
            />
            Refresh
          </Button>
          <Button
            variant="primary"
            size="sm"
            onClick={() => {
              inviteForm.reset();
              setInviteError(null);
              setActionError(null);
              setInviteOpen(true);
            }}
          >
            <MailPlus className="h-3.5 w-3.5" aria-hidden="true" />
            Invite Member
          </Button>
        </div>
      </div>

      {receiptNotice ? (
        <Alert variant="info" className="mb-4">
          {receiptNotice}
        </Alert>
      ) : null}

      {actionError ? (
        <Alert variant="danger" className="mb-4">
          {actionError}
        </Alert>
      ) : null}

      {membersQuery.isLoading ? (
        <LoadingState label="Loading organization members..." />
      ) : membersQuery.isError ? (
        <ErrorState
          message={describeError(membersQuery.error)}
          onRetry={() => void membersQuery.refetch()}
        />
      ) : members.length === 0 ? (
        <EmptyState
          title="No members found"
          description="Invite a registered user by email to add them to this organization."
        />
      ) : (
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>Member</TableHead>
              <TableHead>Account ID</TableHead>
              <TableHead>Membership ID</TableHead>
              <TableHead>Status</TableHead>
              <TableHead>Joined</TableHead>
              <TableHead className="text-right">Actions</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {members.map((member) => {
              const isSelf = member.identityId === accessContext.identityId;
              const isActive = member.status === "ACTIVE";
              return (
                <TableRow key={member.membershipId}>
                  <TableCell>
                    <div className="flex items-center gap-2 font-medium text-[var(--text-primary)]">
                      <span>{formatMemberLabel(member)}</span>
                      {isSelf ? <Lozenge>YOU</Lozenge> : null}
                    </div>
                  </TableCell>
                  <TableCell>
                    <CopyableId value={member.identityId} />
                  </TableCell>
                  <TableCell>
                    <CopyableId value={member.membershipId} />
                  </TableCell>
                  <TableCell>
                    <Lozenge tone={statusTone(member.status)}>
                      {formatStatusLabel(member.status)}
                    </Lozenge>
                  </TableCell>
                  <TableCell className="text-[var(--text-secondary)]">
                    {formatDateTime(member.joinedAt)}
                  </TableCell>
                  <TableCell className="text-right">
                    {isActive ? (
                      <div className="inline-flex items-center gap-2">
                        {isSelf ? (
                          <span className="text-[11px] text-[var(--text-muted)]">
                            Current account
                          </span>
                        ) : null}
                        <Button
                          variant="dangerOutline"
                          size="sm"
                          disabled={isSelf || revokeMutation.isPending}
                          title={isSelf ? "You cannot remove your own membership" : undefined}
                          onClick={() => setMemberToRevoke(member)}
                        >
                          Remove
                        </Button>
                      </div>
                    ) : (
                      <span className="text-xs text-[var(--text-muted)]">Inactive</span>
                    )}
                  </TableCell>
                </TableRow>
              );
            })}
          </TableBody>
        </Table>
      )}

      <section className="mt-6" aria-labelledby="organization-invitations">
        <h2 id="organization-invitations" className="mb-2 text-sm font-semibold">Invitations</h2>
        {invitationsQuery.isLoading ? (
          <LoadingState label="Loading invitations..." />
        ) : invitationsQuery.isError ? (
          <ErrorState message={describeError(invitationsQuery.error)} onRetry={() => void invitationsQuery.refetch()} />
        ) : (
          <>
            {invitationsQuery.data?.incomplete ? (
              <Alert variant="warning" className="mb-4">Some invitations could not be loaded.</Alert>
            ) : null}
            {invitationsQuery.data?.items.length ? (
              <Table>
                <TableHeader>
                  <TableRow>
                    <TableHead>Email</TableHead>
                    <TableHead>Status</TableHead>
                    <TableHead>Expires</TableHead>
                    <TableHead className="text-right">Actions</TableHead>
                  </TableRow>
                </TableHeader>
                <TableBody>
                  {invitationsQuery.data.items.map((invitation) => {
                    const status = invitationStatus(invitation);
                    return (
                      <TableRow key={invitation.invitationId}>
                        <TableCell className="break-all">{invitation.recipientEmail}</TableCell>
                        <TableCell>
                          <Lozenge tone={statusTone(status)}>{formatStatusLabel(status)}</Lozenge>
                        </TableCell>
                        <TableCell>{formatDateTime(invitation.expiresAt)}</TableCell>
                        <TableCell className="text-right">
                          {status === "PENDING" ? (
                            <Button size="sm" disabled={cancelMutation.isPending} onClick={() => setInvitationToCancel(invitation)}>
                              Cancel Invite
                            </Button>
                          ) : null}
                        </TableCell>
                      </TableRow>
                    );
                  })}
                </TableBody>
              </Table>
            ) : <EmptyState title="No invitations found" />}
          </>
        )}
      </section>

      <Dialog
        open={inviteOpen}
        onClose={() => setInviteOpen(false)}
        title="Invite Organization Member"
        description="Send a pending invitation to an existing LivingDocs account email."
      >
        <form
          onSubmit={inviteForm.handleSubmit((values) => inviteMutation.mutate(values))}
          className="space-y-4"
        >
          {inviteError ? <Alert variant="danger">{inviteError}</Alert> : null}
          <div>
            <Label htmlFor="invite-email">Email</Label>
            <Input
              id="invite-email"
              type="email"
              placeholder="teammate@company.com"
              hasError={Boolean(inviteForm.formState.errors.email)}
              {...inviteForm.register("email")}
            />
            {inviteForm.formState.errors.email ? (
              <p className="mt-1 text-xs text-[var(--danger-text)]">
                {inviteForm.formState.errors.email.message}
              </p>
            ) : (
              <p className="mt-1 text-xs text-[var(--text-muted)]">
                Invitations appear in the recipient's Invitations &amp; Requests page once registered.
              </p>
            )}
          </div>

          <div className="flex justify-end gap-2 pt-1">
            <Button onClick={() => setInviteOpen(false)}>Cancel</Button>
            <Button type="submit" variant="primary" disabled={inviteMutation.isPending}>
              {inviteMutation.isPending ? "Sending..." : "Send Invitation"}
            </Button>
          </div>
        </form>
      </Dialog>

      <Dialog
        open={Boolean(invitationToCancel)}
        onClose={() => setInvitationToCancel(null)}
        title="Cancel Pending Invitation"
        description="Withdraw this pending organization invitation."
      >
        <p className="break-all text-sm">{invitationToCancel?.recipientEmail}</p>
        <div className="mt-4 flex justify-end gap-2">
          <Button onClick={() => setInvitationToCancel(null)}>Close</Button>
          <Button variant="primary" disabled={cancelMutation.isPending} onClick={() => {
            if (!invitationToCancel) return;
            if (invitationStatus(invitationToCancel) !== "PENDING") {
              setInvitationToCancel(null);
              void invitationsQuery.refetch();
              return;
            }
            cancelMutation.mutate(invitationToCancel.recipientEmail);
          }}>
            {cancelMutation.isPending ? "Cancelling..." : "Cancel Invitation"}
          </Button>
        </div>
      </Dialog>

      <Dialog
        open={Boolean(memberToRevoke)}
        onClose={() => setMemberToRevoke(null)}
        title="Remove Organization Member"
        description="This revokes the member's access across the organization and all workspaces."
        footer={
          <>
            <Button onClick={() => setMemberToRevoke(null)}>Cancel</Button>
            <Button
              variant="dangerOutline"
              disabled={revokeMutation.isPending}
              onClick={() => {
                if (memberToRevoke) {
                  revokeMutation.mutate(memberToRevoke.membershipId);
                }
              }}
            >
              {revokeMutation.isPending ? "Removing..." : "Confirm Remove"}
            </Button>
          </>
        }
      >
        {memberToRevoke ? (
          <p className="text-[13px] text-[var(--text-secondary)]">
            Are you sure you want to remove{" "}
            <strong className="font-semibold text-[var(--text-primary)]">
              {formatMemberLabel(memberToRevoke)}
            </strong>{" "}
            from the organization?
          </p>
        ) : null}
      </Dialog>
    </div>
  );
}
