import { AxiosHeaders, type AxiosAdapter, type InternalAxiosRequestConfig } from "axios";
import { afterEach, describe, expect, it } from "vitest";
import { apiClient } from "@/api/client/axiosInstance";
import { collectOwnerPages } from "@/api/client/ownerPages";
import {
  listOwnerRepositoryGrants,
  requestRepositoryGrant,
  revokeRepositoryGrant,
  verifyRepositoryGrant,
} from "@/api/repositoryGrantApi";
import {
  acceptInvitation,
  cancelTenantInvitation,
  inviteTenantMember,
  listOwnInvitations,
  revokeTenantMember,
} from "@/api/tenantAdminApi";
import {
  createWorkspace,
  replaceWorkspaceRoles,
} from "@/api/workspaceAdminApi";
import { clearSession, setAccessToken } from "@/auth/session";

describe("Phase 2 S01 API clients", () => {
  const originalAdapter = apiClient.defaults.adapter;

  afterEach(() => {
    apiClient.defaults.adapter = originalAdapter;
    clearSession();
  });

  it("loads the owner grant queue across pages and caps an overstated total", async () => {
    const calls: number[] = [];
    let totalCount = 101;
    apiClient.defaults.adapter = async (config) => {
      expect(config.url).toBe("/api/v1/tenants/t-1/repository-grants");
      const { page, size } = config.params;
      calls.push(page);
      expect(size).toBe(100);
      const items = Array.from({ length: Math.min(size, totalCount - page * size) },
        (_, index) => ({ grantId: String(page * size + index) }));
      return { status: 200, statusText: "OK", config, headers: {},
        data: { code: "REPOSITORY_GRANTS_LOADED", message: "ok", data: { items, totalCount, page, size } } };
    };

    const collect = () => collectOwnerPages(
      (page, size) => listOwnerRepositoryGrants("t-1", page, size),
      (grant) => grant.grantId,
    );
    const complete = await collect();
    expect(complete.incomplete).toBe(false);
    expect(complete.items).toHaveLength(101);
    expect(calls).toEqual([0, 1]);

    calls.length = 0;
    totalCount = 1_000_000;
    const partial = await collect();
    expect(partial.incomplete).toBe(true);
    expect(partial.items).toHaveLength(2_000);
    expect(calls).toHaveLength(20);
  });

  it("handles 202 empty receipts and 204 deletes in tenantAdminApi", async () => {
    setAccessToken("jwt-owner");
    const calls: Array<{ method?: string; url?: string }> = [];

    const adapter: AxiosAdapter = async (config) => {
      calls.push({ method: config.method, url: config.url });
      if (config.url?.endsWith("/tenant-invitations")) {
        return {
          status: 200,
          statusText: "OK",
          headers: {},
          config,
          data: {
            code: "TENANT_INVITATIONS_LOADED",
            message: "ok",
            data: [
              {
                invitationId: "inv-1",
                tenantId: "t-1",
                status: "PENDING",
                expiresAt: "2026-12-12T00:00:00Z",
              },
            ],
          },
        };
      }
      if (config.url?.endsWith("/accept")) {
        return {
          status: 200,
          statusText: "OK",
          headers: {},
          config,
          data: {
            code: "TENANT_INVITATION_ACCEPTED",
            message: "ok",
            data: { membershipId: "tm-1" },
          },
        };
      }
      if (config.method?.toLowerCase() === "delete") {
        return {
          status: 204,
          statusText: "No Content",
          headers: {},
          config,
          data: "",
        };
      }
      return {
        status: 202,
        statusText: "Accepted",
        headers: {},
        config,
        data: { code: "TENANT_INVITATION_RECEIVED", message: "ok", data: null },
      };
    };
    apiClient.defaults.adapter = adapter;

    const list = await listOwnInvitations();
    expect(list).toHaveLength(1);
    const accepted = await acceptInvitation("inv-1");
    expect(accepted.membershipId).toBe("tm-1");
    await expect(inviteTenantMember("t-1", "dev@livingdocs.io")).resolves.toBeUndefined();
    await expect(cancelTenantInvitation("t-1", "dev@livingdocs.io")).resolves.toBeUndefined();
    await expect(revokeTenantMember("t-1", "tm-1")).resolves.toBeUndefined();

    expect(calls.map((c) => `${c.method?.toUpperCase()} ${c.url}`)).toEqual([
      "GET /api/v1/users/me/tenant-invitations",
      "POST /api/v1/users/me/tenant-invitations/inv-1/accept",
      "POST /api/v1/tenants/t-1/invitations",
      "POST /api/v1/tenants/t-1/invitations/cancel",
      "DELETE /api/v1/tenants/t-1/memberships/tm-1",
    ]);
  });

  it("sends Idempotency-Key on createWorkspace (201 & 200 replay) and quoted If-Match on replaceWorkspaceRoles", async () => {
    setAccessToken("jwt-owner");
    const captured: InternalAxiosRequestConfig[] = [];

    apiClient.defaults.adapter = async (config) => {
      captured.push(config);
      if (config.url?.endsWith("/roles")) {
        return {
          status: 200,
          statusText: "OK",
          headers: { etag: '"4"' },
          config,
          data: {
            code: "WORKSPACE_ROLES_REPLACED",
            message: "ok",
            data: {
              workspaceMembershipId: "wm-1",
              tenantId: "t-1",
              workspaceId: "ws-1",
              tenantMembershipId: "tm-1",
              identityId: "id-1",
              status: "ACTIVE",
              roleCodes: ["DEVELOPER", "TECHNICAL_LEAD"],
              roleSetVersion: 4,
            },
          },
        };
      }
      return {
        status: captured.length === 1 ? 201 : 200,
        statusText: "OK",
        headers: {},
        config,
        data: {
          code: "WORKSPACE_CREATED",
          message: "ok",
          data: {
            workspaceId: "ws-1",
            tenantId: "t-1",
            name: "core-docs",
            status: "ACTIVE",
            createdAt: "2026-12-05T03:00:00Z",
          },
        },
      };
    };

    const wsCreated = await createWorkspace("t-1", "core-docs", "11111111-1111-4111-8111-111111111111");
    const wsReplay = await createWorkspace("t-1", "core-docs", "11111111-1111-4111-8111-111111111111");
    expect(wsCreated.workspaceId).toBe("ws-1");
    expect(wsReplay.workspaceId).toBe("ws-1");

    const updated = await replaceWorkspaceRoles("t-1", "ws-1", "wm-1", ["DEVELOPER", "TECHNICAL_LEAD"], 3);
    expect(updated.roleSetVersion).toBe(4);

    expect(AxiosHeaders.from(captured[0].headers).get("Idempotency-Key")).toBe(
      "11111111-1111-4111-8111-111111111111",
    );
    expect(AxiosHeaders.from(captured[2].headers).get("If-Match")).toBe('"3"');
  });

  it("sends Idempotency-Key on requestRepositoryGrant and calls verify/revoke endpoints", async () => {
    setAccessToken("jwt-lead");
    const captured: InternalAxiosRequestConfig[] = [];

    apiClient.defaults.adapter = async (config) => {
      captured.push(config);
      return {
        status: config.url?.endsWith("/repository-grants") ? 201 : 200,
        statusText: "OK",
        headers: {},
        config,
        data: {
          code: "OK",
          message: "ok",
          data: {
            grantId: "gr-1",
            tenantId: "t-1",
            workspaceId: "ws-1",
            workspaceMembershipId: "wm-1",
            repositoryConnectionId: "rc-1",
            status: config.url?.endsWith("/revoke") ? "REVOKED" : "ACTIVE",
            verificationStatus: config.url?.endsWith("/verify") ? "VERIFIED" : "PENDING",
            verificationSource: config.url?.endsWith("/verify") ? "S02" : null,
            effectiveReason: null,
            effective: Boolean(config.url?.endsWith("/verify")),
            verifiedBindingRevision: config.url?.endsWith("/verify") ? 2 : null,
            verifiedAt: null,
            endedAt: null,
          },
        },
      };
    };

    const req = await requestRepositoryGrant(
      "t-1",
      "ws-1",
      {
        workspaceMembershipId: "wm-1",
        repositoryConnectionId: "rc-1",
        provenance: "Need repository access for API specification authoring.",
      },
      "22222222-2222-4222-8222-222222222222",
    );
    expect(req.verificationStatus).toBe("PENDING");
    expect(AxiosHeaders.from(captured[0].headers).get("Idempotency-Key")).toBe(
      "22222222-2222-4222-8222-222222222222",
    );

    const verified = await verifyRepositoryGrant("t-1", "ws-1", "gr-1");
    expect(verified.verificationStatus).toBe("VERIFIED");

    const revoked = await revokeRepositoryGrant("t-1", "ws-1", "gr-1");
    expect(revoked.status).toBe("REVOKED");
  });
});
