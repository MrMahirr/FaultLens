import { http, HttpResponse } from "msw";
import { beforeEach, describe, expect, it } from "vitest";
import { SESSION_COOKIE, useAuthStore } from "@/features/auth/store/auth.store";
import { API, fail, ok, server } from "@/test/msw/server";
import { fakeToken, signInAs } from "@/test/utils";
import { apiClient } from "./client";
import { refreshSession } from "./session";

const fresh = fakeToken("admin", "ADMIN");

beforeEach(() => {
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
