import { useState } from "react";
import { useInfiniteQuery, useQuery } from "@tanstack/react-query";
import { Link, Navigate, useParams } from "react-router-dom";
import {
  listPlatformIdentities, readPlatformIdentity, setPlatformAdminAssignment, setPlatformIdentityStatus, type IdentityStatus,
} from "@/api/platformAdministrationApi";
import { toApiProblem } from "@/api/client/problem";
import { useAuth } from "@/auth/AuthProvider";
import { hasPlatformPermission, platformHref } from "@/auth/platformAccess";
import { CopyableId } from "@/components/shared/CopyableId";
import { Lozenge } from "@/components/shared/Lozenge";
import { Card } from "@/components/ui/card";
import { TableCell, TableRow } from "@/components/ui/table";
import { formatDateTime, formatStatusLabel, UUID_REGEX } from "@/lib/format";
import { PlatformAdminActions } from "./PlatformAdminActions";
import { DirectoryFilters, PlatformPageHeading, PlatformReadState, PlatformResults, usePlatformAdminKey } from "./PlatformAdminContent";

const statuses = ["ACTIVE", "DISABLED", "OTHER_INACTIVE"] as const;

export function PlatformAccountsPage({ adminAccess = false }: { adminAccess?: boolean }) {
  const { identityId } = useParams();
  const base = platformHref(adminAccess ? "administrators" : "accounts");
  const key = usePlatformAdminKey();
  const [filters, setFilters] = useState<{ status?: IdentityStatus; email?: string }>({});
  const query = useInfiniteQuery({
    queryKey: [...key, "accounts", filters],
    queryFn: ({ pageParam, signal }) => listPlatformIdentities(filters, pageParam, signal),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  if (identityId && !UUID_REGEX.test(identityId)) return <Navigate to={base} replace />;
  return <div className="space-y-5">
    <PlatformPageHeading title={adminAccess ? "Platform Administrators" : "Accounts"}
      description={adminAccess ? "Find an account by exact email to review or change its Platform Admin access."
        : "Find platform accounts by exact email and manage their access."} />
    <DirectoryFilters label="Exact email" email statuses={statuses} onApply={(email, status) => setFilters({ email: email || undefined, status })} />
    <div className={identityId ? "grid items-start gap-4 xl:grid-cols-2" : "space-y-4"}>
      <PlatformReadState query={query}>
        <PlatformResults columns={["Email", "Status", "Created"]} query={query}>
          {query.data?.pages.flatMap(({ items }) => items.map((item) => <TableRow key={item.identityId}>
            <TableCell><Link to={`${base}/${item.identityId}`} className="break-all text-[var(--accent-hover)] underline"
              aria-current={identityId === item.identityId ? "true" : undefined}>{item.emailMasked}</Link></TableCell>
            <TableCell><Lozenge tone={item.status === "ACTIVE" ? "success" : "neutral"}>{formatStatusLabel(item.status)}</Lozenge></TableCell>
            <TableCell>{formatDateTime(item.createdAt)}</TableCell>
          </TableRow>)) ?? []}
        </PlatformResults>
      </PlatformReadState>
      {identityId && <AccountDetails key={identityId} id={identityId} base={base} adminAccess={adminAccess} />}
    </div>
  </div>;
}

function AccountDetails({ id, base, adminAccess }: { id: string; base: string; adminAccess: boolean }) {
  const { accessContext } = useAuth();
  const key = usePlatformAdminKey();
  const query = useQuery({ queryKey: [...key, "account", id], queryFn: ({ signal }) => readPlatformIdentity(id, signal) });
  if (query.isError && toApiProblem(query.error).status === 404) return <Navigate to={base} replace />;
  const item = query.data;
  const actions = [];
  if (item && id !== accessContext?.identityId) {
    if (!adminAccess && hasPlatformPermission(accessContext, "PLATFORM_IDENTITY_LIFECYCLE_MANAGE") &&
      (item.status === "DISABLED" || (item.status === "ACTIVE" && !item.platformAdminAssigned))) {
      const status = item.status === "ACTIVE" ? "DISABLED" : "ACTIVE";
      actions.push({
        label: status === "DISABLED" ? "Disable account" : "Enable account",
        apply: (reason: string) => setPlatformIdentityStatus(id, status, item.version, reason),
      });
    }
    if (hasPlatformPermission(accessContext, "PLATFORM_ADMIN_MANAGE") &&
      (item.platformAdminAssigned || (item.status === "ACTIVE" && item.activeTenantId === null))) {
      actions.push({
        label: item.platformAdminAssigned ? "Revoke Platform Admin access" : "Grant Platform Admin access",
        apply: (reason: string) => setPlatformAdminAssignment(id, !item.platformAdminAssigned, item.version, reason),
      });
    }
  }
  return <Card className="min-w-0 space-y-4 p-5">
    <div className="flex flex-wrap items-center justify-between gap-2">
      <h2 className="text-sm font-semibold">Account details</h2>
      <Link className="text-[var(--accent-hover)] underline" to={base}>Close details</Link>
    </div>
    <PlatformReadState query={query}>
      {item && <div className="space-y-3">
        <p className="break-all text-base font-semibold">{item.email}</p>
        <Lozenge tone={item.status === "ACTIVE" ? "success" : "neutral"}>{formatStatusLabel(item.status)}</Lozenge>
        <dl className="space-y-1 text-[13px]">
          <div className="flex justify-between gap-2"><dt>Platform Admin access</dt><dd>{item.platformAdminAssigned ? "Assigned" : "Unassigned"}</dd></div>
          <div className="flex justify-between gap-2"><dt>Active organization ID</dt>
            <dd>{item.activeTenantId ? <CopyableId value={item.activeTenantId} /> : "None"}</dd>
          </div>
        </dl>
        <PlatformAdminActions actions={actions} target={item.email} />
      </div>}
    </PlatformReadState>
  </Card>;
}
