import { useState, type FormEvent } from "react";
import { useInfiniteQuery } from "@tanstack/react-query";
import { auditTargetKinds, listPlatformAudit, type AuditFilters } from "@/api/platformAdministrationApi";
import { CopyableId } from "@/components/shared/CopyableId";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import { Card } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Select } from "@/components/ui/select";
import { TableCell, TableRow } from "@/components/ui/table";
import { formatDateTime, UUID_REGEX } from "@/lib/format";
import { PlatformPageHeading, PlatformReadState, PlatformResults, usePlatformAdminKey } from "./PlatformAdminContent";

const targetLabels = {
  TENANT: "Organization",
  IDENTITY: "Account",
  CATALOG: "Catalog",
  PROVISIONING_REQUEST: "Provisioning request",
};
const maxWindowMs = 90 * 24 * 60 * 60 * 1000;

export function PlatformAuditPage() {
  const key = usePlatformAdminKey();
  const [filters, setFilters] = useState<AuditFilters>({});
  const [formError, setFormError] = useState("");
  const query = useInfiniteQuery({
    queryKey: [...key, "audit", filters],
    queryFn: ({ pageParam, signal }) => listPlatformAudit(filters, pageParam, signal),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });

  function applyFilters(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    const field = (name: string) => String(values.get(name) ?? "").trim() || undefined;
    const actorIdentityId = field("actor");
    const targetId = field("targetId");
    if ([actorIdentityId, targetId].some((value) => value && !UUID_REGEX.test(value))) {
      setFormError("Enter a valid UUID for the actor and target IDs.");
      return;
    }
    const start = field("from");
    const end = field("to");
    const from = start ? new Date(start) : undefined;
    const to = end ? new Date(end) : undefined;
    const windowMs = from ? (to?.getTime() ?? Date.now()) - from.getTime() : 0;
    if ((from && (windowMs <= 0 || windowMs > maxWindowMs || Number.isNaN(windowMs))) || (to && Number.isNaN(to.getTime()))) {
      setFormError("Choose an end after the start and a time range of at most 90 days.");
      return;
    }
    setFormError("");
    setFilters({
      action: field("action"),
      actorIdentityId,
      targetId,
      targetKind: field("kind"),
      from: from?.toISOString(),
      to: to?.toISOString(),
    });
  }

  return (
    <div className="space-y-5">
      <PlatformPageHeading
        title="Audit Logs"
        description="Identity and organization administration events. The default time range is 30 days."
      />
      <Card className="p-4">
        <form className="space-y-3" onSubmit={applyFilters}>
          <div className="grid gap-3 sm:grid-cols-2 xl:grid-cols-3">
            <div className="space-y-1">
              <Label htmlFor="audit-action">Action</Label>
              <Input id="audit-action" name="action" maxLength={64} placeholder="e.g. TENANT_SUSPENDED" />
            </div>
            <div className="space-y-1">
              <Label htmlFor="audit-actor">Actor ID</Label>
              <Input id="audit-actor" name="actor" maxLength={36} />
            </div>
            <div className="space-y-1">
              <Label htmlFor="audit-kind">Target type</Label>
              <Select id="audit-kind" name="kind">
                <option value="">All target types</option>
                {auditTargetKinds.map((kind) => (
                  <option key={kind} value={kind}>{targetLabels[kind]}</option>
                ))}
              </Select>
            </div>
            <div className="space-y-1">
              <Label htmlFor="audit-target">Target ID</Label>
              <Input id="audit-target" name="targetId" maxLength={36} />
            </div>
            <div className="space-y-1">
              <Label htmlFor="audit-from">From (local time)</Label>
              <Input id="audit-from" name="from" type="datetime-local" />
            </div>
            <div className="space-y-1">
              <Label htmlFor="audit-to">To (local time)</Label>
              <Input id="audit-to" name="to" type="datetime-local" />
            </div>
          </div>
          {formError ? <Alert variant="danger">{formError}</Alert> : null}
          <div className="flex gap-2">
            <Button type="submit">Apply filters</Button>
            <Button type="reset" onClick={() => { setFilters({}); setFormError(""); }}>Clear filters</Button>
          </div>
        </form>
      </Card>

      <PlatformReadState query={query}>
        <PlatformResults columns={["Time", "Action", "Actor", "Target", "Reason"]} query={query}>
          {query.data?.pages.flatMap(({ items }) =>
            items.map((item) => (
              <TableRow key={`${item.source}:${item.auditId}`}>
                <TableCell>{formatDateTime(item.occurredAt)}</TableCell>
                <TableCell>
                  <Lozenge className="capitalize">
                    {item.action.toLowerCase().replaceAll("_", " ")}
                  </Lozenge>
                </TableCell>
                <TableCell>
                  {item.actorIdentityId ? <CopyableId value={item.actorIdentityId} /> : "—"}
                </TableCell>
                <TableCell>
                  {targetLabels[item.targetKind]} {item.targetId ? <CopyableId value={item.targetId} /> : null}
                </TableCell>
                <TableCell className="max-w-xs break-words">{item.reason || "—"}</TableCell>
              </TableRow>
            )),
          ) ?? []}
        </PlatformResults>
      </PlatformReadState>
    </div>
  );
}
