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
 * Maps status and verification strings to semantic Lozenge tones.
 */
export function statusTone(value: string): "success" | "pending" | "danger" | "neutral" {
  switch (value) {
    case "ACTIVE":
    case "VERIFIED":
      return "success";
    case "PENDING":
      return "pending";
    case "REVOKED":
    case "REJECTED":
    case "CANCELLED":
    case "EXPIRED":
      return "danger";
    default:
      return "neutral";
  }
}
