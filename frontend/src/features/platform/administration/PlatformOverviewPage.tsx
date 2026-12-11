import { useQuery } from "@tanstack/react-query";
import { Building2, ClipboardList, ShieldCheck, Users } from "lucide-react";
import { Link } from "react-router-dom";
import { readPlatformOverview } from "@/api/platformAdministrationApi";
import { useAuth } from "@/auth/AuthProvider";
import { canOpenPlatformPage, platformHref } from "@/auth/platformAccess";
import { Card } from "@/components/ui/card";
import { formatDateTime } from "@/lib/format";
import { PlatformPageHeading, PlatformReadState, usePlatformAdminKey } from "./PlatformAdminContent";

export function PlatformOverviewPage() {
  const { accessContext } = useAuth();
  const key = usePlatformAdminKey();
  const query = useQuery({ queryKey: [...key, "overview"], queryFn: ({ signal }) => readPlatformOverview(signal) });
  const stats = query.data;
  const cards = stats ? [
    { title: "Provisioning requests", icon: ClipboardList, page: "queue", link: "Open requests",
      counts: [["Pending review", stats.pendingProvisioningRequests], ["Approved, awaiting setup", stats.approvedProvisioningRequests]] },
    { title: "Organizations", icon: Building2, page: "organizations", link: "View organizations",
      counts: [["Active", stats.activeTenants], ["Suspended", stats.suspendedTenants]] },
    { title: "Accounts", icon: Users, page: "accounts", link: "View accounts",
      counts: [["Active", stats.activeIdentities], ["Inactive", stats.inactiveIdentities]] },
    { title: "Platform administrators", icon: ShieldCheck, page: "administrators", link: "Manage access",
      counts: [["With effective access", stats.effectivePlatformAdmins]] },
  ] as const : [];
  return <div className="space-y-5">
    <PlatformPageHeading title="Overview" description="Organization, account, and provisioning activity." />
    <PlatformReadState query={query}>
      <div className="grid gap-3 sm:grid-cols-2 xl:grid-cols-4">
        {cards.map(({ title, icon: Icon, page, link, counts }) => <Card key={page} className="p-4">
          <h2 className="flex items-center gap-2 text-sm font-semibold">
            <span className="grid size-7 shrink-0 place-items-center rounded-[4px] bg-[var(--accent-tint)] text-[var(--accent-hover)]">
              <Icon className="size-4" aria-hidden="true" />
            </span>{title}
          </h2>
          <dl className="my-3 space-y-2 text-[13px]">
            {counts.map(([label, value]) => <div key={label} className="flex items-baseline justify-between gap-2">
              <dt>{label}</dt><dd className="text-lg font-semibold tabular-nums">{value.toLocaleString()}</dd>
            </div>)}
          </dl>
          {canOpenPlatformPage(accessContext, page) && <Link className="text-[var(--accent-hover)] underline" to={platformHref(page)}>{link}</Link>}
        </Card>)}
      </div>
      <p className="mt-3 text-xs text-[var(--text-secondary)]">As of {formatDateTime(stats?.asOf)}</p>
    </PlatformReadState>
  </div>;
}
