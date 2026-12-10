import { requestEnvelope } from "@/api/client/envelope";
import type { TenantProvisioningRequest } from "@/api/tenantProvisioningApi";

export type ProvisioningStatus = TenantProvisioningRequest["status"];
export type ProvisioningDecision = "APPROVE" | "REJECT";

export interface PlatformProvisioningItem extends TenantProvisioningRequest {
  requesterIdentityId: string;
  version: number;
}

interface PlatformProvisioningPage {
  items: PlatformProvisioningItem[];
  page: number;
  size: number;
  totalElements: number;
}

export interface DecisionView {
  requestId: string;
  status: "APPROVED" | "REJECTED";
  version: number;
  decidedAt: string;
}

const queueUrl = "/api/v1/platform/tenant-provisioning-requests";

export async function listPlatformProvisioningRequests(status: ProvisioningStatus, page: number, signal?: AbortSignal) {
  const result = await requestEnvelope<PlatformProvisioningPage>({
    method: "GET", url: queueUrl, params: { status, page, size: 20 }, signal,
  });
  return result.data;
}

export async function decidePlatformProvisioningRequest(requestId: string, decision: ProvisioningDecision,
    reason: string, expectedVersion: number, idempotencyKey: string) {
  const result = await requestEnvelope<DecisionView>({
    method: "POST", url: `${queueUrl}/${encodeURIComponent(requestId)}/decisions`, idempotencyKey,
    data: { decision, reason, expectedVersion },
  });
  return result.data;
}

interface ProvisionedTenant {
  approvedProvisionRequestId: string;
  tenantId: string;
  tenantName: string;
  tenantStatus: "ACTIVE";
  initialOwnerIdentityId: string;
  initialOwnerMembershipId: string;
  provisionedAt: string;
}

export async function provisionPlatformTenant(
  approvedProvisionRequestId: string, expectedVersion: number, idempotencyKey: string,
): Promise<ProvisionedTenant> {
  const result = await requestEnvelope<ProvisionedTenant>({
    method: "POST",
    url: "/api/v1/platform/tenants",
    idempotencyKey,
    data: { approvedProvisionRequestId, expectedVersion },
  });
  return result.data;
}
