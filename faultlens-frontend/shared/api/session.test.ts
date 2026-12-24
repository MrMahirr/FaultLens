import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { SESSION_COOKIE, useAuthStore } from "@/features/auth/store/auth.store";
import { navigateTo } from "@/shared/lib/navigation";
import { API, fail, ok, server } from "@/test/msw/server";
import { fakeToken, signInAs } from "@/test/utils";
import { apiClient } from "./client";
import { Endpoints } from "./endpoints";
import {
  isAuthEndpoint,
  isSessionExpired401,
  refreshSession,
  refreshSessionResult,
} from "./session";

vi.mock("@/shared/lib/navigation", () => ({ navigateTo: vi.fn() }));

const fresh = fakeToken("admin", "ADMIN");

beforeEach(() => {
  vi.mocked(navigateTo).mockClear();
  signInAs("ADMIN", "admin");
  useAuthStore.setState({ token: "expired-token" });
});

describe("401 → refresh → replay", () => {
  it("renews once for concurrent 401s and replays every request with the new token", async () => {
    let refreshes = 0;
    server.use(
      http.post(`${API}/auth/refresh`, () => {
        refreshes += 1;
        return HttpResponse.json(ok({ token: fresh, expires_at: "2099-01-01T00:00:00Z" }));
      }),
      http.get(`${API}/alarms`, ({ request }) =>
        request.headers.get("Authorization") === `Bearer ${fresh}`
          ? HttpResponse.json(ok([]))
          : HttpResponse.json(fail("UNAUTHORIZED", "expired"), { status: 401 }),
      ),
    );

    const results = await Promise.all([
      apiClient.get(`${API}/alarms`),
      apiClient.get(`${API}/alarms`),
      apiClient.get(`${API}/alarms`),
    ]);

    expect(results.map((r) => r.status)).toEqual([200, 200, 200]);
    expect(refreshes).toBe(1);
    expect(useAuthStore.getState().token).toBe(fresh);
    expect(useAuthStore.getState().user?.username).toBe("admin");
  });

  it("logs out when the refresh cookie is no longer valid", async () => {
    server.use(
      http.post(`${API}/auth/refresh`, () =>
        HttpResponse.json(fail("AUTH_FAILED", "Session expired"), { status: 401 }),
      ),
      http.get(`${API}/alarms`, () =>
        HttpResponse.json(fail("UNAUTHORIZED", "expired"), { status: 401 }),
      ),
    );

    await expect(apiClient.get(`${API}/alarms`)).rejects.toMatchObject({
      response: { status: 401 },
    });
    expect(useAuthStore.getState().token).toBeNull();
    expect(navigateTo).toHaveBeenCalledWith("/login");
  });

  it("refreshes and replays POST /account/delete when it answers 401 UNAUTHORIZED", async () => {
    let refreshes = 0;
    let deleteAttempts = 0;
    server.use(
      http.post(`${API}/auth/refresh`, () => {
        refreshes += 1;
        return HttpResponse.json(ok({ token: fresh, expires_at: "2099-01-01T00:00:00Z" }));
      }),
      http.post(`${API}/account/delete`, ({ request }) => {
        deleteAttempts += 1;
        return request.headers.get("Authorization") === `Bearer ${fresh}`
          ? new HttpResponse(null, { status: 204 })
          : HttpResponse.json(fail("UNAUTHORIZED", "expired"), { status: 401 });
      }),
    );

    const response = await apiClient.post(Endpoints.ACCOUNT.DELETE, { password: "Secret-1!" });

    expect(response.status).toBe(204);
    expect(refreshes).toBe(1);
    expect(deleteAttempts).toBe(2);
    expect(useAuthStore.getState().token).toBe(fresh);
    expect(navigateTo).not.toHaveBeenCalled();
  });

  it("does not refresh or log out when POST /account/delete answers 401 INVALID_CREDENTIALS", async () => {
    let refreshes = 0;
    server.use(
      http.post(`${API}/auth/refresh`, () => {
        refreshes += 1;
        return HttpResponse.json(ok({ token: fresh }));
      }),
      http.post(`${API}/account/delete`, () =>
        HttpResponse.json(fail("INVALID_CREDENTIALS", "Invalid password"), { status: 401 }),
      ),
    );

    await expect(
      apiClient.post(Endpoints.ACCOUNT.DELETE, { password: "wrong" }),
    ).rejects.toMatchObject({
      response: { status: 401, data: { error: { code: "INVALID_CREDENTIALS" } } },
    });
    expect(refreshes).toBe(0);
    expect(useAuthStore.getState().token).toBe("expired-token");
    expect(useAuthStore.getState().user?.username).toBe("admin");
    expect(navigateTo).not.toHaveBeenCalled();
  });

  it("refreshes and replays POST /account/identities/google on 401 UNAUTHORIZED, but keeps session on 401 INVALID_CREDENTIALS", async () => {
    let refreshes = 0;
    server.use(
      http.post(`${API}/auth/refresh`, () => {
        refreshes += 1;
        return HttpResponse.json(ok({ token: fresh, expires_at: "2099-01-01T00:00:00Z" }));
      }),
      http.post(`${API}/account/identities/google`, ({ request }) =>
        request.headers.get("Authorization") === `Bearer ${fresh}`
          ? HttpResponse.json(ok({ authorize_url: "https://accounts.google.com/o/oauth2/auth" }))
          : HttpResponse.json(fail("UNAUTHORIZED", "expired"), { status: 401 }),
      ),
    );

    const response = await apiClient.post(Endpoints.ACCOUNT.IDENTITY_GOOGLE, {
      password: "Secret-1!",
    });
    expect(response.status).toBe(200);
    expect(refreshes).toBe(1);

    server.use(
      http.post(`${API}/account/identities/google`, () =>
        HttpResponse.json(fail("INVALID_CREDENTIALS", "Wrong password"), { status: 401 }),
      ),
    );

    await expect(
      apiClient.post(Endpoints.ACCOUNT.IDENTITY_GOOGLE, { password: "wrong" }),
    ).rejects.toMatchObject({
      response: { status: 401, data: { error: { code: "INVALID_CREDENTIALS" } } },
    });
    expect(refreshes).toBe(1);
    expect(useAuthStore.getState().token).toBe(fresh);
    expect(navigateTo).not.toHaveBeenCalled();
  });

  it("never tries to refresh a failed login", async () => {
    let refreshes = 0;
    server.use(
      http.post(`${API}/auth/refresh`, () => {
        refreshes += 1;
        return HttpResponse.json(ok({ token: fresh }));
      }),
      http.post(`${API}/auth/login`, () =>
        HttpResponse.json(fail("AUTH_FAILED", "Invalid username or password"), { status: 401 }),
      ),
    );

    await expect(apiClient.post(`${API}/auth/login`, {})).rejects.toBeDefined();
    expect(refreshes).toBe(0);
  });

  it("bootstraps user and session marker cookie from refresh only when adopt: true is passed", async () => {
    useAuthStore.getState().logout();
    const payload = Buffer.from(
      JSON.stringify({
        sub: "99",
        username: "google.user",
        roles: ["ROLE_VIEWER"],
        exp: 9_999_999_999,
      }),
    ).toString("base64url");
    const oauthToken = `e30.${payload}.sig`;
    server.use(
      http.post(`${API}/auth/refresh`, () =>
        HttpResponse.json(
          ok({
            token: oauthToken,
            expires_at: "2099-01-01T00:00:00Z",
            must_change_password: false,
          }),
        ),
      ),
    );

    const token = await refreshSession({ adopt: true });
    expect(token).toBe(oauthToken);
    expect(useAuthStore.getState().token).toBe(oauthToken);
    expect(useAuthStore.getState().user).toEqual({
      username: "google.user",
      role: "VIEWER",
      mustChangePassword: false,
    });
    expect(document.cookie).toContain(`${SESSION_COOKIE}=`);
  });

  it("does not resurrect the session if logout happens while a plain refresh is pending", async () => {
    let releaseRefresh!: () => void;
    const refreshGate = new Promise<void>((resolve) => {
      releaseRefresh = resolve;
    });
    let refreshStarted!: () => void;
    const refreshBegan = new Promise<void>((resolve) => {
      refreshStarted = resolve;
    });

    server.use(
      http.post(`${API}/auth/refresh`, async () => {
        refreshStarted();
        await refreshGate;
        return HttpResponse.json(ok({ token: fresh, expires_at: "2099-01-01T00:00:00Z" }));
      }),
    );

    const pending = refreshSession();
    await refreshBegan;
    useAuthStore.getState().logout();
    releaseRefresh();

    const token = await pending;
    expect(token).toBeNull();
    expect(useAuthStore.getState().token).toBeNull();
    expect(useAuthStore.getState().user).toBeNull();
    expect(document.cookie).not.toContain(`${SESSION_COOKIE}=`);
  });

  it("applies adoption when an adopt caller joins an already in-flight plain refresh", async () => {
    useAuthStore.getState().logout();
    let refreshes = 0;
    let releaseRefresh!: () => void;
    const refreshGate = new Promise<void>((resolve) => {
      releaseRefresh = resolve;
    });

    const payload = Buffer.from(
      JSON.stringify({
        sub: "101",
        username: "joined.user",
        roles: ["ROLE_EDITOR"],
        exp: 9_999_999_999,
      }),
    ).toString("base64url");
    const oauthToken = `e30.${payload}.sig`;

    server.use(
      http.post(`${API}/auth/refresh`, async () => {
        refreshes += 1;
        await refreshGate;
        return HttpResponse.json(
          ok({
            token: oauthToken,
            expires_at: "2099-01-01T00:00:00Z",
            must_change_password: false,
          }),
        );
      }),
    );

    const plainPromise = refreshSession();
    const adoptPromise = refreshSession({ adopt: true });
    releaseRefresh();

    const [plainToken, adoptToken] = await Promise.all([plainPromise, adoptPromise]);
    expect(refreshes).toBe(1);
    expect(plainToken).toBe(oauthToken);
    expect(adoptToken).toBe(oauthToken);
    expect(useAuthStore.getState().token).toBe(oauthToken);
    expect(useAuthStore.getState().user).toEqual({
      username: "joined.user",
      role: "EDITOR",
      mustChangePassword: false,
    });
    expect(document.cookie).toContain(`${SESSION_COOKIE}=`);
  });
});

describe("refreshSessionResult", () => {
  it.each([401, 403])("calls a %i from the server the end of the session", async (status) => {
    server.use(
      http.post(`${API}/auth/refresh`, () =>
        HttpResponse.json(fail("AUTH_FAILED", "Session expired"), { status }),
      ),
    );
    expect(await refreshSessionResult()).toEqual({ token: null, expired: true });
  });

  it("does not call a network error or a server fault the end of the session", async () => {
    server.use(http.post(`${API}/auth/refresh`, () => HttpResponse.error()));
    expect(await refreshSessionResult()).toEqual({ token: null, expired: false });

    server.use(
      http.post(`${API}/auth/refresh`, () =>
        HttpResponse.json(fail("INTERNAL_ERROR", "boom"), { status: 500 }),
      ),
    );
    expect(await refreshSessionResult()).toEqual({ token: null, expired: false });
  });
});

describe("isAuthEndpoint and isSessionExpired401", () => {
  it.each([
    Endpoints.AUTH.LOGIN,
    Endpoints.AUTH.REFRESH,
    Endpoints.AUTH.LOGOUT,
    Endpoints.AUTH.CONFIRM_EMAIL_CHANGE,
    Endpoints.AUTH.PREVIEW_EMAIL_CHANGE,
    Endpoints.AUTH.CANCEL_EMAIL_CHANGE,
    Endpoints.ACCOUNT.DELETE_CONFIRM,
  ])("exempts public auth/token endpoint %s by URL", (url) => {
    expect(isAuthEndpoint(url)).toBe(true);
    expect(isSessionExpired401(url, "UNAUTHORIZED")).toBe(false);
  });

  it("uses error.code === INVALID_CREDENTIALS instead of URL exemptions for authenticated password-checking endpoints", () => {
    for (const url of [Endpoints.ACCOUNT.DELETE, Endpoints.ACCOUNT.IDENTITY_GOOGLE]) {
      expect(isAuthEndpoint(url)).toBe(false);
      expect(isSessionExpired401(url, "UNAUTHORIZED")).toBe(true);
      expect(isSessionExpired401(url, undefined)).toBe(true);
      expect(isSessionExpired401(url, "INVALID_CREDENTIALS")).toBe(false);
    }
    expect(isAuthEndpoint(Endpoints.ACCOUNT.IDENTITIES)).toBe(false);
    expect(isAuthEndpoint(Endpoints.AUTH.REVOKE_ALL_SESSIONS)).toBe(false);
    expect(isAuthEndpoint(undefined)).toBe(false);
  });
});
