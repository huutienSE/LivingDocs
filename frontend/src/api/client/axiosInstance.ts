import axios, { AxiosHeaders, type AxiosRequestConfig } from "axios";
import { toApiProblem } from "@/api/client/problem";
import { getAccessToken, notifySessionExpired } from "@/auth/session";

export interface ApiRequestConfig extends AxiosRequestConfig {
  /** Omit Authorization header and suppress 401 session-expiry redirect (e.g. login/register). */
  skipAuth?: boolean;
  /** Exact If-Match value (quoted integer version or strong ETag from server). */
  ifMatch?: string;
  /** Valid UUID idempotency key for write mutations. */
  idempotencyKey?: string;
}

/**
 * Generates a RFC 4122 UUID suitable for both S01 and S04 Idempotency-Key headers.
 */
export function createIdempotencyKey(): string {
  if (typeof globalThis.crypto?.randomUUID === "function") {
    return globalThis.crypto.randomUUID();
  }
  return "xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx".replace(/[xy]/g, (ch) => {
    const rand = Math.floor(Math.random() * 16);
    const val = ch === "x" ? rand : (rand & 0x3) | 0x8;
    return val.toString(16);
  });
}

/**
 * Shared Axios client routed through the API Gateway (/api -> Gateway).
 */
export const apiClient = axios.create({
  baseURL: "",
  headers: {
    Accept: "application/json",
  },
});

apiClient.interceptors.request.use((config) => {
  const reqConfig = config as ApiRequestConfig;
  const headers = AxiosHeaders.from(config.headers);

  if (!reqConfig.skipAuth) {
    const token = getAccessToken();
    if (token) {
      headers.set("Authorization", `Bearer ${token}`);
    }
  }

  if (reqConfig.ifMatch !== undefined) {
    headers.set("If-Match", reqConfig.ifMatch);
  }

  if (reqConfig.idempotencyKey !== undefined) {
    headers.set("Idempotency-Key", reqConfig.idempotencyKey);
  }

  config.headers = headers;
  return config;
});

apiClient.interceptors.response.use(
  (response) => response,
  (error: unknown) => {
    const reqConfig = axios.isAxiosError(error)
      ? (error.config as ApiRequestConfig | undefined)
      : undefined;
    const problem = toApiProblem(error);

    if (problem.status === 401 && !reqConfig?.skipAuth) {
      notifySessionExpired();
    }

    return Promise.reject(problem);
  },
);
