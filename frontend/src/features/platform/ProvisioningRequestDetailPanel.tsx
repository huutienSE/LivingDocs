import type { ComponentProps, Ref } from "react";
import { CopyableId } from "@/components/shared/CopyableId";
import { Lozenge } from "@/components/shared/Lozenge";
import { Alert } from "@/components/ui/alert";
import { Card } from "@/components/ui/card";
import { formatDateTime, formatStatusLabel, statusTone } from "@/lib/format";
import { ProvisioningDecisionForm } from "./ProvisioningDecisionForm";
import { ProvisionOrganizationAction } from "./ProvisionOrganizationAction";

interface Props extends ComponentProps<typeof ProvisioningDecisionForm> {
  headingRef?: Ref<HTMLHeadingElement>;
  onCreationResult?: ComponentProps<typeof ProvisionOrganizationAction>["onResult"];
}

export function ProvisioningRequestDetailPanel({ headingRef, onCreationResult, ...formProps }: Props) {
  const { item } = formProps;
  return <Card className="min-w-0 overflow-hidden" aria-label="Request details">
    <div className="border-b border-[var(--border-hairline)] px-4 py-3.5">
      <h2 ref={headingRef} tabIndex={-1} className="text-sm font-semibold">Request details</h2>
    </div>
    <div className="space-y-5 p-4">
      <div><Lozenge tone={item.status === "APPROVED" ? "accent" : statusTone(item.status)}>{formatStatusLabel(item.status)}</Lozenge>
        <h3 className="mt-2 break-words text-lg font-semibold">{item.organizationName}</h3></div>
      <dl className="space-y-3.5 text-[13px]">
        <div><dt className="mb-1 text-xs text-[var(--text-secondary)]">Purpose</dt>
          <dd className="whitespace-pre-wrap break-words">{item.purpose || <span className="text-[var(--text-secondary)]">No purpose provided.</span>}</dd></div>
        <div><dt className="mb-1 text-xs text-[var(--text-secondary)]">Requester ID</dt>
          <dd><CopyableId value={item.requesterIdentityId} full className="max-w-full [&>span]:min-w-0 [&>span]:break-all [&>button]:h-11 [&>button]:w-11 [&>button]:shrink-0 sm:[&>button]:h-8 sm:[&>button]:w-8" /></dd></div>
        <div><dt className="mb-1 text-xs text-[var(--text-secondary)]">Request ID</dt>
          <dd><CopyableId value={item.requestId} full className="max-w-full [&>span]:min-w-0 [&>span]:break-all [&>button]:h-11 [&>button]:w-11 [&>button]:shrink-0 sm:[&>button]:h-8 sm:[&>button]:w-8" /></dd></div>
        <div><dt className="mb-1 text-xs text-[var(--text-secondary)]">Submitted</dt><dd>{formatDateTime(item.createdAt)}</dd></div>
      </dl>
      <div className="border-t border-[var(--border-hairline)] pt-5">
        {item.status === "PENDING" ? <ProvisioningDecisionForm {...formProps} />
          : item.status === "APPROVED" ? <>
            <Alert variant="info"><p className="font-semibold">Organization setup is pending.</p>
              <p>The request is approved. Organization creation is a separate step.</p></Alert>
            {onCreationResult && <ProvisionOrganizationAction item={item} disabled={formProps.disabled}
              onLockChange={formProps.onLockChange} onReload={formProps.onReload}
              onPermissionDenied={formProps.onPermissionDenied} onResult={onCreationResult} />}
          </>
          : item.status === "REJECTED" ? <Alert variant="warning">This request has been rejected. There are no further review actions.</Alert>
          : item.status === "PROVISIONED" ? <Alert variant="success">This request is marked as provisioned. There are no further review actions.</Alert>
          : item.status === "INVALIDATED" ? <Alert variant="warning">The approval has been invalidated. Organization creation is unavailable.</Alert>
          : <Alert variant="warning">This request has an unrecognized status. Review actions are unavailable.</Alert>}
      </div>
    </div>
  </Card>;
}
