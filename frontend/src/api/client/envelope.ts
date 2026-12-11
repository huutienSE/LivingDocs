import type { AxiosResponse } from "axios";
import { apiClient, type ApiRequestConfig } from "@/api/client/axiosInstance";
import { ApiProblemError } from "@/api/client/problem";

export interface SuccessEnvelopeBody<T> {
  code: string;
  message: string;
  data: T;
}

export interface ApiEnvelope<T> {
  data: T;
  code: string;
  message: string;
  etag: string | null;
  status: number;
}

function isEnvelopeObject(value: unknown): value is SuccessEnvelopeBody<unknown> {
  return (
    value !== null &&
    typeof value === "object" &&
    "code" in value &&
    "message" in value &&
    "data" in value
  );
}

function readEtagHeader(response: AxiosResponse): string | null {
  const value = response.headers?.["etag"] ?? response.headers?.["ETag"];
  return typeof value === "string" && value.length > 0 ? value : null;
}

/**
 * Unwraps a raw Axios response from the backend SuccessResponse<T> envelope,
 * handling 204 No Content and 202 Accepted (data: null) safely.
 */
export function unwrapEnvelopeResponse<T>(response: AxiosResponse<unknown>): ApiEnvelope<T> {
  const etag = readEtagHeader(response);

  if (response.status === 204 || response.data === "" || response.data === undefined) {
    return {
      data: null as T,
      code: "NO_CONTENT",
      message: "",
      etag,
      status: response.status,
    };
  }

  if (isEnvelopeObject(response.data)) {
    return {
      data: response.data.data as T,
      code: String(response.data.code),
      message: String(response.data.message),
      etag,
      status: response.status,
    };
  }

  throw new ApiProblemError({
    status: response.status,
    code: "INVALID_ENVELOPE",
    detail: "Unexpected response format received from server.",
  });
}

/**
 * Executes an HTTP request through the shared Axios instance and unwraps SuccessResponse<T>.
 */
export async function requestEnvelope<T>(config: ApiRequestConfig): Promise<ApiEnvelope<T>> {
  const response = await apiClient.request<unknown>(config);
  return unwrapEnvelopeResponse<T>(response);
}
