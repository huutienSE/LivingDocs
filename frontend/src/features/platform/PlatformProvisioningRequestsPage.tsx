import { useEffect, useRef, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { RefreshCw, ShieldCheck } from "lucide-react";
import { ApiProblemError, describeError } from "@/api/client/problem";
import { listPlatformProvisioningRequests, type DecisionView, type ProvisioningStatus } from "@/api/platformProvisioningApi";
import { queryKeys } from "@/api/queryKeys";
import { useAuth } from "@/auth/AuthProvider";
import { EmptyState } from "@/components/shared/EmptyState";
import { ErrorState } from "@/components/shared/ErrorState";
import { LoadingState } from "@/components/shared/LoadingState";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Select } from "@/components/ui/select";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { formatDateTime, formatStatusLabel, shortId, statusTone } from "@/lib/format";
import { ProvisioningRequestDetailPanel } from "./ProvisioningRequestDetailPanel";

const STATUSES: ProvisioningStatus[] = ["PENDING", "APPROVED", "REJECTED", "PROVISIONED", "INVALIDATED"];

export function PlatformProvisioningRequestsPage() {
  const { accessContext, refreshAccessContext } = useAuth();
  const client = useQueryClient();
  const identityId = accessContext?.identityId ?? "";
  const revision = accessContext?.platformAuthority?.authzRevision ?? 0;
  const permissions = accessContext?.platformAuthority?.permissions ?? [];
  const canRead = permissions.includes("PLATFORM_PROVISIONING_REQUEST_READ");
  const canDecide = permissions.includes("PLATFORM_PROVISIONING_REQUEST_DECIDE");
  const canProvision = permissions.includes("PLATFORM_TENANT_PROVISION")
    && permissions.includes("PLATFORM_INITIAL_OWNER_ASSIGN");
  const [status, setStatus] = useState<ProvisioningStatus>("PENDING");
  const [page, setPage] = useState(0);
  // undefined selects the initial row; null deliberately leaves the details empty.
  const [selectedId, setSelectedId] = useState<string | null>();
  const [locked, setLocked] = useState(false);
  const [notice, setNotice] = useState("");
  const [noticeVariant, setNoticeVariant] = useState<"info" | "success" | "warning">("info");
  const [focusDetails, setFocusDetails] = useState(false);
  const detailsHeading = useRef<HTMLHeadingElement>(null);
  const noticeRef = useRef<HTMLDivElement>(null);
  const currentScope = `${identityId}:${revision}`;
  const liveScope = useRef(currentScope);
  liveScope.current = currentScope;
  const queue = useQuery({
    queryKey: queryKeys.platformProvisioningPage(identityId, revision, status, page),
    queryFn: async ({ signal }) => {
      try { return await listPlatformProvisioningRequests(status, page, signal); }
      catch (failure) {
        if (failure instanceof ApiProblemError && failure.status === 403) {
          await refreshAccessContext().catch(() => undefined);
        }
        throw failure;
      }
    },
    enabled: Boolean(identityId) && canRead,
    retry: false,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
  });
  const data = canRead ? queue.data : undefined;
  const selected = selectedId === undefined ? data?.items[0] : data?.items.find(item => item.requestId === selectedId);
  const totalPages = data ? Math.max(1, Math.ceil(data.totalElements / data.size)) : 1;

  useEffect(() => {
    setSelectedId(undefined); setPage(0); setNotice("");
  }, [identityId, revision]);

  useEffect(() => {
    if (!data || queue.isFetching || queue.isError) return;
    if (data.items.length === 0 && page > 0) {
      setPage(Math.min(page - 1, Math.max(0, Math.ceil(data.totalElements / data.size) - 1)));
      setSelectedId(null);
    }
  }, [data, queue.isFetching, queue.isError, page]);

  useEffect(() => {
    if (focusDetails && selected) { detailsHeading.current?.focus(); setFocusDetails(false); }
  }, [focusDetails, selected]);

  useEffect(() => { if (notice) noticeRef.current?.focus(); }, [notice]);

  async function reload() {
    await client.invalidateQueries({ queryKey: queryKeys.platformProvisioning(identityId), refetchType: "none" });
    const result = await queue.refetch();
    if (liveScope.current !== currentScope || result.isError) return false;
    if (selected && !result.data?.items.some(item => item.requestId === selected.requestId)) {
      setNoticeVariant("info");
      setNotice("The selected request is no longer in this queue. Use the status filter to review its latest status.");
      setSelectedId(null);
    }
    return true;
  }

  async function onSuccess(result: DecisionView) {
    await client.invalidateQueries({ queryKey: queryKeys.platformProvisioning(identityId), refetchType: "none" });
    if (liveScope.current !== currentScope) return;
    setSelectedId(null);
    setNoticeVariant("success");
    setNotice(result.status === "APPROVED" ? "Request approved. Organization setup is pending." : "Request rejected.");
    await queue.refetch();
  }

  async function onPermissionDenied() {
    const updated = await refreshAccessContext().catch(() => null);
    if (updated?.identityId === identityId && updated.platformAuthority?.permissions.includes("PLATFORM_PROVISIONING_REQUEST_READ")) {
      await reload();
    }
  }

  async function onCreationResult(
    nextStatus: "PROVISIONED" | "INVALIDATED", message: string, variant: typeof noticeVariant,
  ) {
    await client.invalidateQueries({ queryKey: queryKeys.platformProvisioning(identityId), refetchType: "none" });
    if (liveScope.current !== currentScope) return;
    setStatus(nextStatus);
    setPage(0);
    setSelectedId(null);
    setNoticeVariant(variant);
    setNotice(message);
  }

  return <section className="space-y-5">
    <nav aria-label="Breadcrumb" className="flex gap-2 text-xs text-[var(--text-secondary)]">
      <span>Platform</span><span aria-hidden="true">/</span><span>Organization requests</span>
    </nav>
    <div className="flex flex-col justify-between gap-3 sm:flex-row sm:items-start">
      <div><h1 className="text-2xl font-semibold tracking-tight">Organization requests</h1>
        <p className="mt-1.5 text-[13px] text-[var(--text-secondary)]">Review requests for a new organization.</p>
      </div>
      <span className="flex items-center gap-1.5 text-xs text-[var(--text-secondary)]"><ShieldCheck className="h-4 w-4" aria-hidden="true" />Platform access</span>
    </div>
    {notice && <div ref={noticeRef} tabIndex={-1}><Alert variant={noticeVariant}>{notice}</Alert></div>}
    <div className="flex flex-wrap items-end justify-between gap-3">
      <div className="flex items-end gap-2.5">
        <label className="block w-44 space-y-1 text-xs font-medium" htmlFor="platform-status">Status
          <Select id="platform-status" value={status} disabled={locked || !canRead} onChange={event => {
            setStatus(event.target.value as ProvisioningStatus); setPage(0); setSelectedId(null); setNotice("");
          }}>{STATUSES.map(value => <option key={value} value={value}>{formatStatusLabel(value)}</option>)}</Select>
        </label>
        <Button className="min-h-11 sm:min-h-8" disabled={locked || queue.isFetching || !canRead} onClick={() => void reload()}>
          <RefreshCw className={`h-3.5 w-3.5 ${queue.isFetching ? "animate-spin" : ""}`} aria-hidden="true" />
          {queue.isFetching ? "Refreshing..." : "Refresh"}
        </Button>
      </div>
      <p className="text-xs text-[var(--text-secondary)]">Newest first{data && !queue.isError ? ` · ${data.totalElements} ${formatStatusLabel(status).toLowerCase()} request${data.totalElements === 1 ? "" : "s"}` : ""}</p>
    </div>
    {!canRead && <ErrorState title="Queue access is no longer available" message="Your permissions have changed. Contact a platform administrator if you need access." />}
    {canRead && queue.isPending && <LoadingState label="Loading organization requests..." />}
    {canRead && queue.isError && <ErrorState title="Requests could not be loaded" message={describeError(queue.error)}
      onRetry={() => void reload()} retryDisabled={locked || queue.isFetching} />}
    {canRead && data && <>
      {queue.isError && <Alert variant="warning">Previously loaded requests are shown below. Refresh successfully before making a decision.</Alert>}
      <div className="grid min-w-0 items-start gap-5 min-[1100px]:grid-cols-[minmax(0,1.65fr)_minmax(340px,1fr)]">
        <Card className="min-w-0 overflow-hidden">
          <div className="flex items-center justify-between gap-3 border-b border-[var(--border-hairline)] px-5 py-4">
            <h2 className="text-sm font-semibold">Request queue</h2>
            <span className="text-xs text-[var(--text-secondary)]">{data.items.length ? `${page * data.size + 1}–${page * data.size + data.items.length} of ${data.totalElements}` : "0 results"}</span>
          </div>
          {data.items.length === 0 ? <div className="p-5"><EmptyState title={`No ${formatStatusLabel(status).toLowerCase()} requests`}
            description={status === "PENDING" ? "New requests will appear here when they are submitted." : "There are no requests with this status."} /></div>
            : <div className="max-h-[360px] overflow-auto p-4 sm:max-h-[510px]" role="region" aria-label="Scrollable requests table" tabIndex={0}>
              <Table className="min-w-[570px]">
                <TableHeader><TableRow><TableHead scope="col">Organization / requester</TableHead><TableHead scope="col">Status</TableHead><TableHead scope="col">Submitted</TableHead></TableRow></TableHeader>
                <TableBody>{data.items.map(item => <TableRow key={item.requestId} className={selected?.requestId === item.requestId ? "bg-[var(--bg-selected)]" : undefined}>
                  <TableCell><button type="button" className="min-h-11 max-w-[230px] break-words text-left font-medium text-[var(--accent-primary)] hover:underline sm:min-h-8"
                    disabled={locked} aria-current={selected?.requestId === item.requestId ? "true" : undefined}
                    aria-label={`View ${item.organizationName}`} onClick={() => { setSelectedId(item.requestId); setNotice(""); setFocusDetails(true); }}>
                    {item.organizationName}</button><p className="font-mono-meta text-[var(--text-secondary)]" title={item.requesterIdentityId}>{shortId(item.requesterIdentityId)}</p></TableCell>
                  <TableCell><Lozenge tone={item.status === "APPROVED" ? "accent" : statusTone(item.status)}>{formatStatusLabel(item.status)}</Lozenge></TableCell>
                  <TableCell className="text-xs text-[var(--text-secondary)]">{formatDateTime(item.createdAt)}</TableCell>
                </TableRow>)}</TableBody>
              </Table>
            </div>}
          <div className="flex flex-wrap items-center justify-between gap-3 border-t border-[var(--border-default)] px-5 py-3.5 text-xs text-[var(--text-secondary)]">
            <span>20 requests per page</span><div className="flex items-center gap-2">
              <Button className="min-h-11 sm:min-h-8" size="sm" disabled={page === 0 || locked || queue.isFetching} onClick={() => { setPage(page - 1); setSelectedId(null); }}>Previous</Button>
              <span>Page {page + 1} of {totalPages}</span>
              <Button className="min-h-11 sm:min-h-8" size="sm" disabled={page + 1 >= totalPages || locked || queue.isFetching} onClick={() => { setPage(page + 1); setSelectedId(null); }}>Next</Button>
            </div>
          </div>
        </Card>
        {selected ? <ProvisioningRequestDetailPanel key={`${identityId}:${selected.requestId}`} item={selected} headingRef={detailsHeading}
          canDecide={canDecide} disabled={queue.isError || queue.isFetching} onLockChange={setLocked}
          onCreationResult={canProvision ? onCreationResult : undefined}
          onReload={reload} onPermissionDenied={onPermissionDenied} onSuccess={onSuccess} />
          : <Card className="min-w-0 p-5"><h2 className="text-sm font-semibold">Request details</h2>
            <p className="py-12 text-center text-[13px] text-[var(--text-secondary)]">Select a request to view its details.</p></Card>}
      </div>
      <p className="text-xs text-[var(--text-secondary)]">Showing requests with the selected status. Approval does not create an organization.</p>
    </>}
  </section>;
}
