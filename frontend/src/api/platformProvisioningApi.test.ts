import { AxiosHeaders, type InternalAxiosRequestConfig } from "axios";
import { afterEach, describe, expect, it } from "vitest";
import { apiClient } from "@/api/client/axiosInstance";
import { decidePlatformProvisioningRequest, listPlatformProvisioningRequests, provisionPlatformTenant } from "./platformProvisioningApi";
import { queryKeys } from "./queryKeys";

const originalAdapter = apiClient.defaults.adapter;
afterEach(() => { apiClient.defaults.adapter = originalAdapter; });

describe("platform provisioning API", () => {
  it("sends the selected filter/page and cancellation signal, and unwraps its page", async () => {
    const signal = new AbortController().signal;
    const data = { items: [], page: 2, size: 20, totalElements: 41 };
    let captured!: InternalAxiosRequestConfig;
    apiClient.defaults.adapter = async config => {
      captured = config;
      return { config, status: 200, statusText: "OK", headers: {}, data: { code: "PLATFORM_PROVISIONING_REQUESTS_LOADED", message: "ok", data } };
    };
    expect(await listPlatformProvisioningRequests("APPROVED", 2, signal)).toEqual(data);
    expect(captured.method).toBe("get");
    expect(captured.url).toBe("/api/v1/platform/tenant-provisioning-requests");
    expect(captured.params).toEqual({ status: "APPROVED", page: 2, size: 20 });
    expect(captured.signal).toBe(signal);
  });

  it("sends only decision/reason/version in the body and preserves the idempotency header", async () => {
    let captured!: InternalAxiosRequestConfig;
    const receipt = { requestId: "request/one", status: "APPROVED", version: 4, decidedAt: "2026-12-10T00:00:00Z" };
    apiClient.defaults.adapter = async config => {
      captured = config;
      return { config, status: 200, statusText: "OK", headers: {}, data: { code: "PLATFORM_PROVISIONING_REQUEST_DECIDED", message: "ok", data: receipt } };
    };
    const key = "5902469b-4da7-46c5-b1f2-3b4fc8278468";
    expect(await decidePlatformProvisioningRequest("request/one", "APPROVE", "Reviewed request", 3, key)).toEqual(receipt);
    expect(captured.method).toBe("post");
    expect(captured.url).toBe("/api/v1/platform/tenant-provisioning-requests/request%2Fone/decisions");
    expect(JSON.parse(captured.data)).toEqual({ decision: "APPROVE", reason: "Reviewed request", expectedVersion: 3 });
    expect(AxiosHeaders.from(captured.headers).get("Idempotency-Key")).toBe(key);
    expect(AxiosHeaders.from(captured.headers).get("If-Match")).toBeUndefined();
  });

  it("isolates authority/filter/page cache while retaining an actor prefix for invalidation", () => {
    const key = queryKeys.platformProvisioningPage("actor", 7, "PENDING", 0);
    expect(key.slice(0, 2)).toEqual(queryKeys.platformProvisioning("actor"));
    expect(key).not.toEqual(queryKeys.platformProvisioningPage("other", 7, "PENDING", 0));
    expect(key).not.toEqual(queryKeys.platformProvisioningPage("actor", 8, "PENDING", 0));
    expect(key).not.toEqual(queryKeys.platformProvisioningPage("actor", 7, "APPROVED", 0));
    expect(key).not.toEqual(queryKeys.platformProvisioningPage("actor", 7, "PENDING", 1));
  });

  it.each([201, 200])("sends the approved request version and unwraps the HTTP %i creation receipt", async status => {
    let captured!: InternalAxiosRequestConfig;
    const data = {
      approvedProvisionRequestId: "request-one", tenantId: "tenant-one", tenantName: "Engineering",
      tenantStatus: "ACTIVE", initialOwnerIdentityId: "requester", initialOwnerMembershipId: "membership-one",
      provisionedAt: "2026-12-11T00:00:00Z",
    };
    apiClient.defaults.adapter = async config => {
      captured = config;
      return { config, status, statusText: "OK", headers: {}, data: { code: "TENANT_PROVISIONED", message: "ok", data } };
    };
    const key = "5902469b-4da7-46c5-b1f2-3b4fc8278468";
    expect(await provisionPlatformTenant("request-one", 4, key)).toEqual(data);
    expect(captured.method).toBe("post");
    expect(captured.url).toBe("/api/v1/platform/tenants");
    expect(JSON.parse(captured.data)).toEqual({ approvedProvisionRequestId: "request-one", expectedVersion: 4 });
    expect(AxiosHeaders.from(captured.headers).get("Idempotency-Key")).toBe(key);
  });
});
