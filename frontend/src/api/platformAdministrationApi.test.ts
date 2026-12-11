import { afterEach, expect, it } from "vitest";
import type { InternalAxiosRequestConfig } from "axios";
import { apiClient } from "@/api/client/axiosInstance";
import {
  listPlatformAudit, listPlatformIdentities, listPlatformTenants, readPlatformIdentity, readPlatformOverview,
  readPlatformTenant, setPlatformAdminAssignment, setPlatformIdentityStatus, setPlatformTenantStatus,
} from "./platformAdministrationApi";

const originalAdapter = apiClient.defaults.adapter;
afterEach(() => { apiClient.defaults.adapter = originalAdapter; });

it("maps API-173–181 to exact Gateway methods, filters and versioned bodies", async () => {
  const calls: InternalAxiosRequestConfig[] = [];
  const payload = { items: [], nextCursor: "opaque" };
  apiClient.defaults.adapter = async (config) => {
    calls.push(config);
    return { config, status: 200, statusText: "OK", headers: {}, data: { code: "OK", message: "OK", data: payload } };
  };
  const signal = new AbortController().signal;
  const reason = "Approved by operator";

  await readPlatformOverview(signal);
  expect(await listPlatformTenants({ status: "ACTIVE", q: "Blue" }, "a/+b", signal)).toEqual(payload);
  await readPlatformTenant("org/one", signal);
  await setPlatformTenantStatus("org/one", "SUSPENDED", 4, reason);
  await listPlatformIdentities({ status: "DISABLED", email: "casey@example.test" }, "next", signal);
  await readPlatformIdentity("member", signal);
  await setPlatformIdentityStatus("member", "ACTIVE", 5, reason);
  await setPlatformAdminAssignment("member", true, 6, reason);
  await listPlatformAudit({ targetKind: "TENANT", targetId: "org", action: "TENANT_SUSPENDED" }, "audit", signal);

  expect(calls.map(({ method, url }) => [method, url?.replace("/api/v1/platform", "")])).toEqual([
    ["get", "/overview"], ["get", "/tenants"], ["get", "/tenants/org%2Fone"],
    ["put", "/tenants/org%2Fone/status"], ["get", "/identities"], ["get", "/identities/member"],
    ["put", "/identities/member/status"], ["put", "/identities/member/platform-admin"], ["get", "/s01/audit-events"],
  ]);
  expect(calls[1].params).toEqual({ status: "ACTIVE", q: "Blue", cursor: "a/+b", size: 20 });
  expect(calls[4].params).toEqual({ status: "DISABLED", email: "casey@example.test", cursor: "next", size: 20 });
  expect(calls[8].params).toEqual({ targetKind: "TENANT", targetId: "org", action: "TENANT_SUSPENDED", cursor: "audit", size: 20 });
  expect(calls.filter(({ method }) => method === "get").every((call) => call.signal === signal)).toBe(true);
  expect(calls.filter(({ method }) => method === "put").map(({ data }) => JSON.parse(data))).toEqual([
    { status: "SUSPENDED", expectedAuthzRevision: 4, reason },
    { status: "ACTIVE", expectedVersion: 5, reason },
    { assigned: true, expectedVersion: 6, reason },
  ]);
});
