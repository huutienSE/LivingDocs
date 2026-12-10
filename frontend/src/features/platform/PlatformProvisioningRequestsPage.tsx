import { useRef, useState } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { createIdempotencyKey } from "@/api/client/axiosInstance";
import { ApiProblemError, describeError } from "@/api/client/problem";
import {
  decidePlatformProvisioningRequest, listPlatformProvisioningRequests, provisionPlatformTenant,
  type PlatformProvisioningItem, type ProvisioningDecision, type ProvisioningStatus,
} from "@/api/platformProvisioningApi";
import { useAuth } from "@/auth/AuthProvider";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Select } from "@/components/ui/select";
import { Textarea } from "@/components/ui/textarea";
import { formatDateTime, formatStatusLabel, statusTone } from "@/lib/format";

const STATUSES: ProvisioningStatus[] = ["PENDING", "APPROVED", "REJECTED", "PROVISIONED", "INVALIDATED"];

export function PlatformProvisioningRequestsPage() {
  const { accessContext, refreshAccessContext } = useAuth();
  const queryClient = useQueryClient();
  const scopeKey = ["platformProvisioningQueue", accessContext?.identityId];
  const permissions = accessContext?.platformAuthority?.permissions ?? [];
  const canDecide = permissions.includes("PLATFORM_PROVISIONING_REQUEST_DECIDE");
  const canProvision = permissions.includes("PLATFORM_TENANT_PROVISION")
    && permissions.includes("PLATFORM_INITIAL_OWNER_ASSIGN");
  const [status, setStatus] = useState<ProvisioningStatus>("PENDING");
  const [page, setPage] = useState(0);
  const [selected, setSelected] = useState<{ item: PlatformProvisioningItem; decision: ProvisioningDecision }>();
  const [provisioning, setProvisioning] = useState<PlatformProvisioningItem>();
  const [reason, setReason] = useState("");
  const [error, setError] = useState("");
  const [notice, setNotice] = useState("");
  const attempt = useRef<{ fingerprint: string; key: string } | null>(null);
  const provisionAttempt = useRef<{ requestId: string; version: number; key: string } | null>(null);
  const queue = useQuery({
    queryKey: [...scopeKey, status, page],
    queryFn: async ({ signal }) => {
      try {
        return await listPlatformProvisioningRequests(status, page, signal);
      } catch (failure) {
        if (failure instanceof ApiProblemError && failure.status === 403) {
          await refreshAccessContext().catch(() => undefined);
        }
        throw failure;
      }
    },
    retry: false,
  });
  const decision = useMutation({
    mutationFn: ({ item, decision: action }: NonNullable<typeof selected>) => {
      const normalized = reason.trim();
      const fingerprint = JSON.stringify([item.requestId, action, normalized, item.version]);
      if (attempt.current?.fingerprint !== fingerprint) {
        attempt.current = { fingerprint, key: createIdempotencyKey() };
      }
      return decidePlatformProvisioningRequest(item.requestId, action, normalized, item.version, attempt.current.key);
    },
    onMutate: () => { setError(""); setNotice(""); },
    onSuccess: async (result) => {
      attempt.current = null;
      setSelected(undefined);
      setReason("");
      setNotice(`Request ${result.status.toLowerCase()}.`);
      await queryClient.invalidateQueries({ queryKey: scopeKey });
    },
    onError: async (failure) => {
      setError(describeError(failure));
      if (failure instanceof ApiProblemError && failure.status === 409) {
        attempt.current = null;
        setSelected(undefined);
        await queryClient.invalidateQueries({ queryKey: scopeKey });
      }
      if (failure instanceof ApiProblemError && failure.status === 403) {
        setSelected(undefined);
        await refreshAccessContext().catch(() => undefined);
      }
    },
  });

  const provision = useMutation({
    mutationFn: (item: PlatformProvisioningItem) => {
      if (provisionAttempt.current?.requestId !== item.requestId || provisionAttempt.current.version !== item.version) {
        provisionAttempt.current = { requestId: item.requestId, version: item.version, key: createIdempotencyKey() };
      }
      return provisionPlatformTenant(item.requestId, item.version, provisionAttempt.current.key);
    },
    onMutate: () => { setError(""); setNotice(""); },
    onSuccess: async ({ tenantName }) => {
      provisionAttempt.current = null;
      setProvisioning(undefined);
      setStatus("PROVISIONED");
      setPage(0);
      setNotice(`Tenant ${tenantName} was provisioned.`);
      await queryClient.invalidateQueries({ queryKey: scopeKey });
    },
    onError: async (failure) => {
      setError(describeError(failure));
      if (failure instanceof ApiProblemError && failure.status === 409) {
        provisionAttempt.current = null;
        setProvisioning(undefined);
        if (failure.code === "PROVISIONING_REQUEST_APPROVAL_INVALIDATED") {
          setError("The requester is no longer eligible. The approval has been invalidated.");
          setStatus("INVALIDATED");
          setPage(0);
        }
        await queryClient.invalidateQueries({ queryKey: scopeKey });
      }
      if (failure instanceof ApiProblemError && failure.status === 403) {
        setProvisioning(undefined);
        await refreshAccessContext().catch(() => undefined);
      }
    },
  });
  const busy = decision.isPending || provision.isPending;

  function select(item: PlatformProvisioningItem, action: ProvisioningDecision) {
    setProvisioning(undefined);
    setSelected({ item, decision: action });
    setReason("");
    setError("");
    setNotice("");
  }

  return (
    <section className="space-y-4">
      <h1 className="text-xl font-semibold">Tenant provisioning requests</h1>
      <label className="block w-48 space-y-1">
        <span>Status</span>
        <Select value={status} disabled={busy} onChange={(event) => {
          setStatus(event.target.value as ProvisioningStatus);
          setPage(0);
          setSelected(undefined);
          setProvisioning(undefined);
        }}>
          {STATUSES.map((value) => <option key={value} value={value}>{formatStatusLabel(value)}</option>)}
        </Select>
      </label>
      {notice && <Alert variant="info">{notice}</Alert>}
      {error && <Alert variant="danger">{error}</Alert>}
      {queue.isPending && <LoadingState label="Loading provisioning requests..." />}
      {queue.isError && <ErrorState message={describeError(queue.error)} onRetry={() => void queue.refetch()} />}
      {queue.data && !queue.isError && <>
        {queue.data.items.length === 0 && <p>No requests on this page.</p>}
        {queue.data.items.map((item) => (
          <Card key={item.requestId} className="space-y-2 p-4">
            <div className="flex items-center gap-3">
              <h2 className="font-semibold">{item.organizationName}</h2>
              <Lozenge tone={statusTone(item.status)}>{formatStatusLabel(item.status)}</Lozenge>
            </div>
            {item.purpose && <p className="whitespace-pre-wrap break-words">{item.purpose}</p>}
            <p className="text-xs text-[var(--text-secondary)]">
              {formatDateTime(item.createdAt)} · Requester {item.requesterIdentityId}
            </p>
            {canDecide && item.status === "PENDING" && (
              <div className="flex gap-2">
                <Button disabled={decision.isPending} onClick={() => select(item, "APPROVE")}>Approve</Button>
                <Button disabled={decision.isPending} onClick={() => select(item, "REJECT")}>Reject</Button>
              </div>
            )}
            {canProvision && item.status === "APPROVED" && (
              provisioning?.requestId === item.requestId ? (
                <div className="space-y-2">
                  <p>Create a Tenant and assign this requester as the Initial Owner?</p>
                  <div className="flex gap-2">
                    <Button variant="primary" disabled={busy} onClick={() => provision.mutate(provisioning)}>
                      Confirm provisioning
                    </Button>
                    <Button disabled={busy} onClick={() => setProvisioning(undefined)}>Cancel</Button>
                  </div>
                </div>
              ) : (
                <Button disabled={busy} onClick={() => {
                  setSelected(undefined);
                  setProvisioning(item);
                  setError("");
                  setNotice("");
                }}>Provision Tenant</Button>
              )
            )}
            {selected?.item.requestId === item.requestId && (
              <form className="space-y-2" onSubmit={(event) => {
                event.preventDefault();
                if (canDecide && reason.trim().length >= 8 && !decision.isPending) decision.mutate(selected);
              }}>
                <label className="block">
                  <span>Decision reason</span>
                  <Textarea value={reason} maxLength={500} required disabled={decision.isPending}
                    onChange={(event) => setReason(event.target.value)} />
                </label>
                <div className="flex gap-2">
                  <Button type="submit" variant="primary" disabled={reason.trim().length < 8 || decision.isPending}>
                    {selected.decision === "APPROVE" ? "Confirm approval" : "Confirm rejection"}
                  </Button>
                  <Button disabled={decision.isPending} onClick={() => setSelected(undefined)}>Cancel</Button>
                </div>
              </form>
            )}
          </Card>
        ))}
        <div className="flex items-center gap-3">
          <Button disabled={page === 0 || busy} onClick={() => {
            setSelected(undefined);
            setProvisioning(undefined);
            setPage(page - 1);
          }}>Previous</Button>
          <span>Page {page + 1}</span>
          <Button disabled={(page + 1) * queue.data.size >= queue.data.totalElements || busy}
            onClick={() => { setSelected(undefined); setProvisioning(undefined); setPage(page + 1); }}>Next</Button>
        </div>
      </>}
    </section>
  );
}
