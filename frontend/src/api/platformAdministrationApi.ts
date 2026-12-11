import { requestEnvelope } from "@/api/client/envelope";

export interface PlatformOverview {
  activeTenants: number;
  suspendedTenants: number;
  activeIdentities: number;
  inactiveIdentities: number;
  effectivePlatformAdmins: number;
  pendingProvisioningRequests: number;
  approvedProvisioningRequests: number;
  asOf: string;
}

interface CursorPage<T> {
  items: T[];
  nextCursor: string | null;
}

export type TenantStatus = "ACTIVE" | "SUSPENDED";
export type IdentityStatus = "ACTIVE" | "DISABLED" | "OTHER_INACTIVE";

interface TenantSummary {
  tenantId: string;
  name: string;
  status: TenantStatus;
  createdAt: string;
}

interface PlatformTenant extends TenantSummary {
  authzRevision: number;
  activeMemberCount: number;
  eligibleOwnerCount: number;
}

interface IdentitySummary {
  identityId: string;
  emailMasked: string;
  status: IdentityStatus;
  createdAt: string;
}

interface PlatformIdentity extends Omit<IdentitySummary, "emailMasked"> {
  email: string;
  updatedAt: string;
  activeTenantId: string | null;
  platformAdminAssigned: boolean;
  version: number;
}

export const auditTargetKinds = ["TENANT", "IDENTITY", "CATALOG", "PROVISIONING_REQUEST"] as const;
type AuditTargetKind = typeof auditTargetKinds[number];

interface AuditEvent {
  auditId: string;
  source: "PLATFORM_AUTHORITY" | "PROVISIONING_REQUEST";
  actorIdentityId: string | null;
  action: string;
  targetKind: AuditTargetKind;
  targetId: string | null;
  occurredAt: string;
  reason: string | null;
}

export interface AuditFilters {
  action?: string;
  actorIdentityId?: string;
  targetKind?: string;
  targetId?: string;
  from?: string;
  to?: string;
}

const platform = "/api/v1/platform";
const tenantPath = (id: string) => `${platform}/tenants/${encodeURIComponent(id)}`;
const identityPath = (id: string) => `${platform}/identities/${encodeURIComponent(id)}`;

async function read<T>(url: string, signal?: AbortSignal, params?: Record<string, unknown>) {
  return (await requestEnvelope<T>({ method: "GET", url, signal, params })).data;
}

function update(url: string, data: object) {
  return requestEnvelope({ method: "PUT", url, data });
}

export function readPlatformOverview(signal?: AbortSignal) {
  return read<PlatformOverview>(`${platform}/overview`, signal);
}

export function listPlatformTenants(filters: { status?: TenantStatus; q?: string }, cursor?: string, signal?: AbortSignal) {
  return read<CursorPage<TenantSummary>>(`${platform}/tenants`, signal, { ...filters, cursor, size: 20 });
}

export function readPlatformTenant(id: string, signal?: AbortSignal) {
  return read<PlatformTenant>(tenantPath(id), signal);
}

export function setPlatformTenantStatus(id: string, status: TenantStatus, expectedAuthzRevision: number, reason: string) {
  return update(`${tenantPath(id)}/status`, { status, expectedAuthzRevision, reason });
}

export function listPlatformIdentities(filters: { status?: IdentityStatus; email?: string }, cursor?: string, signal?: AbortSignal) {
  return read<CursorPage<IdentitySummary>>(`${platform}/identities`, signal, { ...filters, cursor, size: 20 });
}

export function readPlatformIdentity(id: string, signal?: AbortSignal) {
  return read<PlatformIdentity>(identityPath(id), signal);
}

export function setPlatformIdentityStatus(id: string, status: "ACTIVE" | "DISABLED", expectedVersion: number, reason: string) {
  return update(`${identityPath(id)}/status`, { status, expectedVersion, reason });
}

export function setPlatformAdminAssignment(id: string, assigned: boolean, expectedVersion: number, reason: string) {
  return update(`${identityPath(id)}/platform-admin`, { assigned, expectedVersion, reason });
}

export function listPlatformAudit(filters: AuditFilters, cursor?: string, signal?: AbortSignal) {
  return read<CursorPage<AuditEvent>>(`${platform}/s01/audit-events`, signal, { ...filters, cursor, size: 20 });
}
