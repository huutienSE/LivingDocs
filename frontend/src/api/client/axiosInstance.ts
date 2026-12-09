import axios, { AxiosHeaders, type AxiosRequestConfig, type InternalAxiosRequestConfig } from "axios";
import { ApiProblemError, toApiProblem } from "@/api/client/problem";
import {
  getAccessToken, getSessionGeneration, isSessionSigningOut,
  notifySessionExpired, refreshSessionAccessToken,
} from "@/auth/session";

export interface ApiRequestConfig extends AxiosRequestConfig {
  /** Omit Authorization header and suppress 401 session-expiry redirect (e.g. login/register). */
  skipAuth?: boolean;
  /** Exact If-Match value (quoted integer version or strong ETag from server). */
  ifMatch?: string;
  /** Valid UUID idempotency key for write mutations. */
  idempotencyKey?: string;
  _retriedAfterRefresh?: boolean;
  _sessionGeneration?: number;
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

  if (!reqConfig.skipAuth && !config.url?.startsWith("/api/v1/auth/")) {
    if (reqConfig._sessionGeneration !== undefined &&
        reqConfig._sessionGeneration !== getSessionGeneration()) {
      throw new ApiProblemError({ status: 0, code: "SESSION_CHANGED" });
    }
    reqConfig._sessionGeneration = getSessionGeneration();
    const token = getAccessToken();
    if (token) {
      headers.set("Authorization", `Bearer ${token}`);
    }
  } else {
    headers.delete("Authorization");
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
  async (error: unknown) => {
    const reqConfig = axios.isAxiosError(error)
      ? (error.config as (InternalAxiosRequestConfig & ApiRequestConfig) | undefined)
      : undefined;
    const problem = toApiProblem(error);

    if (problem.status !== 401 || !reqConfig || reqConfig.skipAuth ||
        reqConfig.url?.startsWith("/api/v1/auth/") || isSessionSigningOut() ||
        reqConfig._sessionGeneration !== getSessionGeneration()) {
      throw problem;
    }

    if (reqConfig._retriedAfterRefresh) {
      const token = getAccessToken();
      if (!token || reqConfig.headers.get("Authorization") === `Bearer ${token}`) {
        notifySessionExpired();
      }
      throw problem;
    }

    const generation = getSessionGeneration();
    const headers = AxiosHeaders.from(reqConfig.headers);
    let token = getAccessToken();
    try {
      if (!token || headers.get("Authorization") === `Bearer ${token}`) {
        token = await refreshSessionAccessToken();
      }
    } catch (refreshError) {
      const failure = toApiProblem(refreshError);
      if (generation === getSessionGeneration() && (failure.status === 401 || failure.status === 403)) {
        notifySessionExpired();
      }
      throw failure;
    }
    if (generation !== getSessionGeneration()) throw problem;
    if (!token) {
      notifySessionExpired();
      throw problem;
    }

    const method = (reqConfig.method ?? "get").toUpperCase();
    if (!["GET", "HEAD", "OPTIONS"].includes(method) && !headers.get("Idempotency-Key")) {
      throw new ApiProblemError({ status: 401, code: "SESSION_RESTORED_RETRY_ACTION" });
    }
    return apiClient.request({ ...reqConfig, _retriedAfterRefresh: true } as ApiRequestConfig);
  },
);
