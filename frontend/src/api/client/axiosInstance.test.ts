import { AxiosHeaders, type AxiosAdapter, type InternalAxiosRequestConfig } from "axios";
import { afterEach, describe, expect, it, vi } from "vitest";
import { apiClient, createIdempotencyKey, type ApiRequestConfig } from "@/api/client/axiosInstance";
import { ApiProblemError } from "@/api/client/problem";
import {
  beginSessionSignOut,
  clearSession,
  configureSessionRefresh,
  finishSessionSignOut,
  getAccessToken,
  setAccessToken,
  subscribeSessionExpired,
} from "@/auth/session";

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((settle) => { resolve = settle; });
  return { promise, resolve };
}

function unauthorized(config: InternalAxiosRequestConfig) {
  return { isAxiosError: true, config, response: { status: 401, headers: {}, data: "" } };
}

describe("apiClient interceptors", () => {
  const originalAdapter = apiClient.defaults.adapter;
  let disconnectRefresh: (() => void) | undefined;
  let unsubscribeExpired: (() => void) | undefined;

  function startSession(refresh: () => Promise<string>) {
    document.cookie = "ld_csrf=test-csrf; Path=/";
    vi.stubGlobal("navigator", { locks: { request: (_name: string, run: () => unknown) => run() } });
    setAccessToken("expired-jwt");
    disconnectRefresh = configureSessionRefresh(refresh);
    const expired = vi.fn();
    unsubscribeExpired = subscribeSessionExpired(expired);
    return expired;
  }

  afterEach(() => {
    apiClient.defaults.adapter = originalAdapter;
    disconnectRefresh?.();
    unsubscribeExpired?.();
    finishSessionSignOut();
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

  it("expires the session when the retried request also returns 401", async () => {
    const refresh = vi.fn(async () => "fresh-jwt");
    const expired = startSession(refresh);
    const adapter = vi.fn<AxiosAdapter>(async (config) => { throw unauthorized(config); });
    apiClient.defaults.adapter = adapter;

    await expect(apiClient.get("/api/v1/read")).rejects.toMatchObject({ status: 401 });
    expect(adapter).toHaveBeenCalledTimes(2);
    expect(adapter.mock.calls[1][0].headers.get("Authorization")).toBe("Bearer fresh-jwt");
    expect(refresh).toHaveBeenCalledTimes(1);
    expect(expired).toHaveBeenCalledTimes(1);
    expect(getAccessToken()).toBeNull();
  });

  it("uses the rotated token for a delayed 401 from the same session", async () => {
    const refresh = vi.fn(async () => "fresh-jwt");
    const expired = startSession(refresh);
    const lateRequestStarted = deferred<void>();
    const releaseLate401 = deferred<void>();
    const attempts: string[] = [];
    apiClient.defaults.adapter = async (config) => {
      const authorization = config.headers.get("Authorization");
      attempts.push(`${config.url}: ${authorization}`);
      if (authorization === "Bearer fresh-jwt") {
        return { status: 200, statusText: "OK", config, headers: {}, data: "" };
      }
      if (config.url === "/api/v1/late") {
        lateRequestStarted.resolve();
        await releaseLate401.promise;
      }
      throw unauthorized(config);
    };

    const lateRequest = apiClient.get("/api/v1/late");
    await lateRequestStarted.promise;
    await apiClient.get("/api/v1/first");
    releaseLate401.resolve();

    await expect(lateRequest).resolves.toMatchObject({ status: 200 });
    expect(attempts).toEqual([
      "/api/v1/late: Bearer expired-jwt",
      "/api/v1/first: Bearer expired-jwt",
      "/api/v1/first: Bearer fresh-jwt",
      "/api/v1/late: Bearer fresh-jwt",
    ]);
    expect(refresh).toHaveBeenCalledTimes(1);
    expect(expired).not.toHaveBeenCalled();
  });

  it.each([
    { status: 401, code: "SESSION_INVALID", expires: true },
    { status: 403, code: "SESSION_CSRF_INVALID", expires: true },
    { status: 503, code: "SESSION_SECURITY_UNAVAILABLE", expires: false },
    { status: 429, code: "SESSION_RATE_LIMITED", expires: false },
  ])("handles refresh failure $status without replaying the request", async ({ status, code, expires }) => {
    const failure = new ApiProblemError({ status, code });
    const refresh = vi.fn().mockRejectedValue(failure);
    const expired = startSession(refresh);
    const adapter = vi.fn<AxiosAdapter>(async (config) => { throw unauthorized(config); });
    apiClient.defaults.adapter = adapter;

    await expect(apiClient.get("/api/v1/read")).rejects.toBe(failure);
    expect(adapter).toHaveBeenCalledTimes(1);
    expect(refresh).toHaveBeenCalledTimes(1);
    expect(expired).toHaveBeenCalledTimes(expires ? 1 : 0);
    expect(getAccessToken()).toBe(expires ? null : "expired-jwt");
  });

  it.each(["logout", "account switch"])("discards a pending refresh after %s", async (action) => {
    const refreshStarted = deferred<void>();
    const finishRefresh = deferred<string>();
    const expired = startSession(() => {
      refreshStarted.resolve();
      return finishRefresh.promise;
    });
    const adapter = vi.fn<AxiosAdapter>(async (config) => { throw unauthorized(config); });
    apiClient.defaults.adapter = adapter;

    const request = apiClient.get("/api/v1/read");
    await refreshStarted.promise;
    if (action === "logout") {
      beginSessionSignOut();
      clearSession();
      finishSessionSignOut();
    } else {
      clearSession();
      setAccessToken("new-account-jwt");
    }
    finishRefresh.resolve("old-account-jwt");

    await expect(request).rejects.toMatchObject({ status: 401 });
    expect(adapter).toHaveBeenCalledTimes(1);
    expect(expired).not.toHaveBeenCalled();
    expect(getAccessToken()).toBe(action === "logout" ? null : "new-account-jwt");
  });
});
