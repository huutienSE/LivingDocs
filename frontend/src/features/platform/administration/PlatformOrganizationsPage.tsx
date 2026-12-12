import { useState } from "react";
import { useInfiniteQuery, useQuery } from "@tanstack/react-query";
import { Link, Navigate, useParams } from "react-router-dom";
import { listPlatformTenants, readPlatformTenant, setPlatformTenantStatus, type TenantStatus } from "@/api/platformAdministrationApi";
import { toApiProblem } from "@/api/client/problem";
import { useAuth } from "@/auth/AuthProvider";
import { canOpenPlatformPage, hasPlatformPermission, platformHref } from "@/auth/platformAccess";
import { Lozenge } from "@/components/shared/Lozenge";
import { Card } from "@/components/ui/card";
import { TableCell, TableRow } from "@/components/ui/table";
import { formatDateTime, formatStatusLabel, UUID_REGEX } from "@/lib/format";
import { PlatformAdminActions } from "./PlatformAdminActions";
import { DirectoryFilters, PlatformPageHeading, PlatformReadState, PlatformResults, usePlatformAdminKey } from "./PlatformAdminContent";

const base = platformHref("organizations");
const statuses = ["ACTIVE", "SUSPENDED"] as const;

export function PlatformOrganizationsPage() {
  const { tenantId } = useParams();
  const { accessContext } = useAuth();
  const key = usePlatformAdminKey();
  const [filters, setFilters] = useState<{ status?: TenantStatus; q?: string }>({});
  const query = useInfiniteQuery({
    queryKey: [...key, "organizations", filters],
    queryFn: ({ pageParam, signal }) => listPlatformTenants(filters, pageParam, signal),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  if (tenantId && !UUID_REGEX.test(tenantId)) return <Navigate to={base} replace />;
  return <div className="space-y-5">
    <PlatformPageHeading title="Organizations" description="Find existing organizations and manage their availability." />
    {canOpenPlatformPage(accessContext, "queue") && <Link className="inline-block text-[var(--accent-hover)] underline" to={platformHref("queue")}>
      Open provisioning requests
    </Link>}
    <DirectoryFilters label="Organization name prefix" statuses={statuses} onApply={(q, status) => setFilters({ q: q || undefined, status })} />
    <div className={tenantId ? "grid items-start gap-4 xl:grid-cols-2" : "space-y-4"}>
      <PlatformReadState query={query}>
        <PlatformResults columns={["Organization", "Status", "Created"]} query={query}>
          {query.data?.pages.flatMap(({ items }) => items.map((item) => <TableRow key={item.tenantId}>
            <TableCell><Link to={`${base}/${item.tenantId}`} className="break-words text-[var(--accent-hover)] underline"
              aria-current={tenantId === item.tenantId ? "true" : undefined}>{item.name}</Link></TableCell>
            <TableCell><Lozenge tone={item.status === "ACTIVE" ? "success" : "neutral"}>{formatStatusLabel(item.status)}</Lozenge></TableCell>
            <TableCell>{formatDateTime(item.createdAt)}</TableCell>
          </TableRow>)) ?? []}
        </PlatformResults>
      </PlatformReadState>
      {tenantId && <OrganizationDetails key={tenantId} id={tenantId} />}
    </div>
  </div>;
}

function OrganizationDetails({ id }: { id: string }) {
  const { accessContext } = useAuth();
  const key = usePlatformAdminKey();
  const query = useQuery({ queryKey: [...key, "organization", id], queryFn: ({ signal }) => readPlatformTenant(id, signal) });
  if (query.isError && toApiProblem(query.error).status === 404) return <Navigate to={base} replace />;
  const item = query.data;
  const actions = item && hasPlatformPermission(accessContext, "PLATFORM_TENANT_LIFECYCLE_MANAGE") ? [{
    label: item.status === "ACTIVE" ? "Suspend organization" : "Reactivate organization",
    apply: (reason: string) => setPlatformTenantStatus(id, item.status === "ACTIVE" ? "SUSPENDED" : "ACTIVE", item.authzRevision, reason),
  }] : [];
  return <Card className="min-w-0 space-y-4 p-5">
    <div className="flex flex-wrap items-center justify-between gap-2">
      <h2 className="text-sm font-semibold">Organization details</h2>
      <Link className="text-[var(--accent-hover)] underline" to={base}>Close details</Link>
    </div>
    <PlatformReadState query={query}>
      {item && <div className="space-y-3">
        <p className="break-words text-base font-semibold">{item.name}</p>
        <Lozenge tone={item.status === "ACTIVE" ? "success" : "neutral"}>{formatStatusLabel(item.status)}</Lozenge>
        <dl className="space-y-1 text-[13px]">
          <div className="flex justify-between gap-2"><dt>Active members</dt><dd>{item.activeMemberCount}</dd></div>
          <div className="flex justify-between gap-2"><dt>Eligible owners</dt><dd>{item.eligibleOwnerCount}</dd></div>
        </dl>
        <PlatformAdminActions actions={actions} target={item.name} />
      </div>}
    </PlatformReadState>
  </Card>;
}
