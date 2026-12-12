export const UUID_REGEX = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Returns the first 8 characters of a UUID or identifier for compact table display.
 */
export function shortId(id: string): string {
  return id.slice(0, 8);
}

/**
 * Formats a member display label, preferring email when available and falling back to a short account ID.
 */
export function formatMemberLabel(member: {
  email?: string | null;
  identityId: string;
}): string {
  const trimmed = member.email?.trim();
  if (trimmed) {
    return trimmed;
  }
  return `Member ${shortId(member.identityId)}`;
}

/**
 * Formats an ISO-8601 timestamp into a concise readable date-time string.
 */
export function formatDateTime(iso: string | null | undefined): string {
  if (!iso) {
    return "—";
  }
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) {
    return "—";
  }
  return new Intl.DateTimeFormat("en-US", {
    dateStyle: "medium",
    timeStyle: "short",
  }).format(date);
}

const statusLabels: Record<string, string> = {
  ACCEPTED: "Accepted",
  ACTIVE: "Active",
  APPROVED: "Approved",
  ARCHIVED: "Archived",
  CANCELLED: "Cancelled",
  DISABLED: "Disabled",
  ENDED: "Ended",
  EXPIRED: "Expired",
  INVALIDATED: "Invalidated",
  OTHER_INACTIVE: "Other inactive",
  PENDING: "Pending",
  PROVISIONED: "Provisioned",
  REJECTED: "Rejected",
  REVOKED: "Revoked",
  SUSPENDED: "Suspended",
  VERIFIED: "Verified",
};

export function formatStatusLabel(status: string): string {
  return statusLabels[status] ?? "Unknown";
}

/**
 * Returns the UTF-8 byte length of a string for backend byte-budget validation.
 */
export function utf8ByteLength(value: string): number {
  return new TextEncoder().encode(value).length;
}

/**
 * Formats an uppercase enum token into concise human-readable product English.
 */
export function formatWorkflowLabel(value: string | null | undefined): string {
  if (!value) {
    return "—";
  }
  switch (value) {
    case "IN_REVIEW":
      return "In Review";
    case "STAFF_REVIEW":
      return "Staff Review";
    case "MANAGER_APPROVAL":
      return "Manager Approval";
    case "NEEDS_REVALIDATION":
      return "Needs Revalidation";
    case "RETURN_FOR_REVISION":
      return "Returned for Revision";
    case "FINAL_APPROVE":
      return "Final Approve";
    case "RETURN_TO_STAFF":
      return "Return to Staff";
    case "RETURN_TO_DEVELOPER":
      return "Return to Developer";
    case "REJECT":
      return "Reject";
    case "USER_AUTHORIZATION_REQUIRED":
      return "Authorization Required";
    case "AUTHORIZATION_PENDING":
      return "Authorization Pending";
    case "INSTALLATION_SELECTION_REQUIRED":
      return "Select Installation";
    case "VERIFIED_SUFFICIENT":
      return "Verified";
    case "VERIFIED_INSUFFICIENT":
      return "Missing Permissions";
    case "INSTALLATION_SUSPENDED":
      return "Suspended";
    case "TRACKED_BRANCH":
      return "Branch";
    case "PR":
      return "Pull Request";
    case "DOCUMENT_PUBLISHED_RESOLVED":
      return "Resolved on Publish";
    case "RESOLVED":
      return "Resolved";
    case "NO_RELEVANT_IMPACT":
      return "No Relevant Impact";
    case "RELEVANT_IMPACT":
      return "Relevant Impact";
    case "DRAFT_CREATED":
      return "Draft Created";
    default:
      return value
        .toLowerCase()
        .split("_")
        .map((part) => (part.length > 0 ? part[0].toUpperCase() + part.slice(1) : ""))
        .join(" ");
  }
}

/**
 * Maps status and verification strings to semantic Lozenge tones.
 */
export function statusTone(value: string): "success" | "pending" | "danger" | "neutral" {
  switch (value) {
    case "ACTIVE":
    case "VERIFIED":
    case "APPROVED":
    case "PUBLISHED":
    case "PROVISIONED":
    case "PASS":
    case "FINAL_APPROVE":
    case "VERIFIED_SUFFICIENT":
    case "AUTHORIZED":
    case "RESOLVED":
    case "DOCUMENT_PUBLISHED_RESOLVED":
    case "NO_RELEVANT_IMPACT":
    case "DRAFT_CREATED":
      return "success";
    case "PENDING":
    case "IN_REVIEW":
    case "STAFF_REVIEW":
    case "MANAGER_APPROVAL":
    case "USER_AUTHORIZATION_REQUIRED":
    case "AUTHORIZATION_PENDING":
    case "INSTALLATION_SELECTION_REQUIRED":
    case "INCONCLUSIVE":
    case "PREVIEW":
    case "PREPARING":
    case "INDEXING":
    case "EXECUTING":
    case "MATERIALIZING":
      return "pending";
    case "REVOKED":
    case "REJECTED":
    case "CANCELLED":
    case "INVALIDATED":
    case "EXPIRED":
    case "NEEDS_REVALIDATION":
    case "RETURN_FOR_REVISION":
    case "RETURN_TO_STAFF":
    case "RETURN_TO_DEVELOPER":
    case "REJECT":
    case "VERIFIED_INSUFFICIENT":
    case "INSTALLATION_SUSPENDED":
    case "RELEVANT_IMPACT":
    case "BLOCKED":
    case "STALE":
    case "TIMED_OUT":
      return "danger";
    default:
      return "neutral";
  }
}
