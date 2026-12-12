import { requestEnvelope } from "@/api/client/envelope";

export interface TenantProvisioningRequestInput {
  organizationName: string;
  purpose: string | null;
}

export interface TenantProvisioningRequest extends TenantProvisioningRequestInput {
  requestId: string;
  status: "PENDING" | "APPROVED" | "REJECTED" | "PROVISIONED" | "INVALIDATED";
  createdAt: string;
}

export interface TenantProvisioningRequestPage {
  items: TenantProvisioningRequest[];
  page: number;
  size: number;
  totalElements: number;
}

const requestsUrl = "/api/v1/tenant-provisioning-requests";

export async function listOwnTenantProvisioningRequests(signal?: AbortSignal) {
  const envelope = await requestEnvelope<TenantProvisioningRequestPage>({
    method: "GET",
    url: `${requestsUrl}/me`,
    signal,
  });
  return envelope.data;
}

export async function submitTenantProvisioningRequest(
  data: TenantProvisioningRequestInput, idempotencyKey: string,
): Promise<TenantProvisioningRequest> {
  const envelope = await requestEnvelope<TenantProvisioningRequest>({
    method: "POST",
    url: requestsUrl,
    idempotencyKey,
    data,
  });
  return envelope.data;
}
