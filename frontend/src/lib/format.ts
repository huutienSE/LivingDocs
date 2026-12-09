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
  ARCHIVED: "Archived",
  CANCELLED: "Cancelled",
  ENDED: "Ended",
  EXPIRED: "Expired",
  PENDING: "Pending",
  REJECTED: "Rejected",
  REVOKED: "Revoked",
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
    case "TRACKED_BRANCH":
      return "Branch";
    case "PR":
      return "Pull Request";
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
    case "PASS":
      return "success";
    case "PENDING":
    case "IN_REVIEW":
    case "STAFF_REVIEW":
    case "MANAGER_APPROVAL":
      return "pending";
    case "REVOKED":
    case "REJECTED":
    case "CANCELLED":
    case "EXPIRED":
    case "NEEDS_REVALIDATION":
    case "RETURN_FOR_REVISION":
      return "danger";
    default:
      return "neutral";
  }
}
