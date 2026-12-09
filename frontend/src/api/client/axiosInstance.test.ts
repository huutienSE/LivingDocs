import { AxiosHeaders, type AxiosAdapter, type InternalAxiosRequestConfig } from "axios";
import { afterEach, describe, expect, it, vi } from "vitest";
import { apiClient, createIdempotencyKey, type ApiRequestConfig } from "@/api/client/axiosInstance";
import { ApiProblemError } from "@/api/client/problem";
import {
  clearSession,
  configureSessionRefresh,
  getAccessToken,
  setAccessToken,
  subscribeSessionExpired,
} from "@/auth/session";

describe("apiClient interceptors", () => {
  const originalAdapter = apiClient.defaults.adapter;

  afterEach(() => {
    apiClient.defaults.adapter = originalAdapter;
    clearSession();
    document.cookie = "ld_csrf=; Max-Age=0; Path=/";
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it("attaches Bearer JWT, exact If-Match, and Idempotency-Key headers", async () => {
    setAccessToken("jwt-in-memory-123");
    let capturedConfig: InternalAxiosRequestConfig | undefined;

    const adapter: AxiosAdapter = async (config) => {
      capturedConfig = config;
      return {
        status: 200,
        statusText: "OK",
        headers: {},
        config,
        data: { code: "OK", message: "ok", data: {} },
      };
    };
    apiClient.defaults.adapter = adapter;

    const idemKey = createIdempotencyKey();
    await apiClient.request({
      method: "PUT",
      url: "/api/v1/workspaces/ws-1/memberships/m-1/roles",
      ifMatch: '"3"',
      idempotencyKey: idemKey,
    } as ApiRequestConfig);

    const headers = AxiosHeaders.from(capturedConfig?.headers);
    expect(headers.get("Authorization")).toBe("Bearer jwt-in-memory-123");
    expect(headers.get("If-Match")).toBe('"3"');
    expect(headers.get("Idempotency-Key")).toBe(idemKey);
  });

  it("omits Authorization header when skipAuth is enabled", async () => {
    setAccessToken("jwt-should-not-leak");
    let capturedConfig: InternalAxiosRequestConfig | undefined;

    apiClient.defaults.adapter = async (config) => {
      capturedConfig = config;
      return {
        status: 200,
        statusText: "OK",
        headers: {},
        config,
        data: { code: "OK", message: "ok", data: {} },
      };
    };

    await apiClient.request({
      method: "POST",
      url: "/api/v1/auth/login",
      skipAuth: true,
    } as ApiRequestConfig);

    const headers = AxiosHeaders.from(capturedConfig?.headers);
    expect(headers.get("Authorization")).toBeUndefined();
  });

  it("clears in-memory session and notifies listeners on 401 without calling /refresh", async () => {
    setAccessToken("expired-jwt");
    const expiredSpy = vi.fn();
    const unsubscribe = subscribeSessionExpired(expiredSpy);
    const requestedUrls: string[] = [];

    apiClient.defaults.adapter = async (config) => {
      requestedUrls.push(config.url ?? "");
      return Promise.reject({
        isAxiosError: true,
        config,
        response: {
          status: 401,
          statusText: "Unauthorized",
          headers: {},
          data: "",
          config,
        },
      });
    };

    await expect(apiClient.get("/api/v1/users/me/access-context")).rejects.toBeInstanceOf(
      ApiProblemError,
    );

    expect(getAccessToken()).toBeNull();
    expect(expiredSpy).toHaveBeenCalledTimes(1);
    expect(requestedUrls).toEqual(["/api/v1/users/me/access-context"]);
    unsubscribe();
  });

  it("shares one refresh and replays only reads and keyed writes with the same headers", async () => {
    document.cookie = "ld_csrf=test-csrf; Path=/";
    vi.stubGlobal("navigator", { locks: { request: (_name: string, run: () => unknown) => run() } });
    setAccessToken("expired-jwt");
    const refresh = vi.fn(async () => "fresh-jwt");
    const disconnect = configureSessionRefresh(refresh);
    const attempts: InternalAxiosRequestConfig[] = [];
    apiClient.defaults.adapter = async (config) => {
      attempts.push(config);
      if (config.headers.get("Authorization") !== "Bearer fresh-jwt") {
        throw { isAxiosError: true, config, response: { status: 401, headers: {}, data: "" } };
      }
      return { status: 200, statusText: "OK", config, headers: {}, data: "" };
    };
    try {
      const results = await Promise.allSettled([
        apiClient.get("/api/v1/read"),
        apiClient.request({
          method: "PATCH", url: "/api/v1/keyed", data: { value: 1 },
          idempotencyKey: "stable-key", ifMatch: '"1"',
        } as ApiRequestConfig),
        apiClient.post("/api/v1/unsafe", { value: 2 }),
      ]);

      expect(results.map(({ status }) => status)).toEqual(["fulfilled", "fulfilled", "rejected"]);
      expect(results[2]).toMatchObject({ reason: { code: "SESSION_RESTORED_RETRY_ACTION" } });
      expect(refresh).toHaveBeenCalledTimes(1);
      expect(attempts.filter(({ url }) => url === "/api/v1/unsafe")).toHaveLength(1);
      const keyed = attempts.filter(({ url }) => url === "/api/v1/keyed");
      expect(keyed).toHaveLength(2);
      expect(keyed[1].headers.get("Idempotency-Key")).toBe("stable-key");
      expect(keyed[1].headers.get("If-Match")).toBe('"1"');
      expect(keyed[1].data).toBe(keyed[0].data);
    } finally {
      disconnect();
    }
  });
});
