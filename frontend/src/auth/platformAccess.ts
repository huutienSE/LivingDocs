import type { AccessContext } from "@/api/authApi";

export const platformPages = {
  queue: { path: "provisioning-requests", permissions: ["PLATFORM_PROVISIONING_REQUEST_READ"] },
  overview: { path: "overview", permissions: ["PLATFORM_OVERVIEW_READ"] },
  organizations: { path: "organizations", permissions: ["PLATFORM_TENANT_READ"] },
  accounts: { path: "accounts", permissions: ["PLATFORM_IDENTITY_READ"] },
  administrators: { path: "platform-administrators", permissions: ["PLATFORM_IDENTITY_READ", "PLATFORM_ADMIN_MANAGE"] },
  audit: { path: "audit-logs", permissions: ["PLATFORM_AUDIT_READ"] },
} as const;

export type PlatformPage = keyof typeof platformPages;

export function hasPlatformPermission(context: AccessContext | null, permission: string) {
  return context?.platformAuthority?.permissions.includes(permission) ?? false;
}

export function canOpenPlatformPage(context: AccessContext | null, page: PlatformPage) {
  return platformPages[page].permissions.every((permission) => hasPlatformPermission(context, permission));
}

export function platformHref(page: PlatformPage) {
  return `/platform/${platformPages[page].path}`;
}

export function resolvePlatformHome(context: AccessContext | null) {
  const page = (Object.keys(platformPages) as PlatformPage[]).find((key) => canOpenPlatformPage(context, key));
  return page ? platformHref(page) : null;
}

export const platformPlannedSections = ["auth", "triggers", "ai", "retention"] as const;
export type PlatformConfigurationSection = typeof platformPlannedSections[number];
