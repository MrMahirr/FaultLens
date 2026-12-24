import { http, HttpResponse } from "msw";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { navigateTo } from "@/shared/lib/navigation";
import { API, fail, ok, server } from "@/test/msw/server";
import { apiClient, PROJECT_HEADER, runInProject, setActiveProjectId } from "./client";
import { Endpoints } from "./endpoints";

vi.mock("@/shared/lib/navigation", () => ({ navigateTo: vi.fn() }));

describe("apiClient interceptors", () => {
  beforeEach(() => {
    vi.mocked(navigateTo).mockClear();
    useAuthStore.setState({ token: null, user: null });
    setActiveProjectId(null);
    localStorage.clear();
  });

  afterEach(() => {
    setActiveProjectId(null);
  });

  it("sends the stored token as a Bearer header", async () => {
    useAuthStore.setState({ token: "jwt-123", user: { username: "admin", role: "ADMIN" } });
    let authorization: string | null = null;
    server.use(
      http.get(`${API}/alarms/stats`, ({ request }) => {
        authorization = request.headers.get("authorization");
        return HttpResponse.json(ok({ active: 0 }));
      }),
    );

    await apiClient.get(`${API}/alarms/stats`);

    expect(authorization).toBe("Bearer jwt-123");
  });

  it("sends no Authorization header when logged out", async () => {
    let authorization: string | null = "unset";
    server.use(
      http.get(`${API}/alarms/stats`, ({ request }) => {
        authorization = request.headers.get("authorization");
        return HttpResponse.json(ok({}));
      }),
    );

    await apiClient.get(`${API}/alarms/stats`);

    expect(authorization).toBeNull();
  });

  it("leaves the Authorization header out of a request marked skipAuth, even when signed in", async () => {
    useAuthStore.setState({ token: "jwt-123", user: { username: "admin", role: "ADMIN" } });
    let authorization: string | null = "unset";
    server.use(
      http.post(Endpoints.INVITATIONS.PREVIEW, ({ request }) => {
        authorization = request.headers.get("authorization");
        return HttpResponse.json(ok({}));
      }),
    );

    await apiClient({ method: "POST", url: Endpoints.INVITATIONS.PREVIEW, skipAuth: true });

    expect(authorization).toBeNull();
  });

  it("does not treat a 401 of the public invitation endpoints as an expired session", async () => {
    useAuthStore.setState({ token: "jwt-123", user: { username: "admin", role: "ADMIN" } });
    server.use(
      http.post(Endpoints.INVITATIONS.PREVIEW, () =>
        HttpResponse.json(fail("UNAUTHORIZED", "no"), { status: 401 }),
      ),
    );

    await expect(
      apiClient({ method: "POST", url: Endpoints.INVITATIONS.PREVIEW, skipAuth: true }),
    ).rejects.toBeDefined();

    expect(useAuthStore.getState().token).toBe("jwt-123");
    expect(navigateTo).not.toHaveBeenCalled();
  });

  it("converts request bodies to snake_case and responses to camelCase", async () => {
    let body: unknown;
    server.use(
      http.post(`${API}/deployments`, async ({ request }) => {
        body = await request.json();
        return HttpResponse.json(
          ok({ id: 1, service_name: "orders", deployed_at: "2026-11-04T10:00:00Z" }),
        );
      }),
    );

    const response = await apiClient.post(`${API}/deployments`, {
      serviceName: "orders",
      deployedBy: "ci",
    });

    expect(body).toEqual({ service_name: "orders", deployed_by: "ci" });
    expect(response.data.data).toEqual({
      id: 1,
      serviceName: "orders",
      deployedAt: "2026-11-04T10:00:00Z",
    });
  });

  it("logs out on 401", async () => {
    useAuthStore.setState({ token: "expired", user: { username: "admin", role: "ADMIN" } });
    server.use(
      http.get(`${API}/alarms`, () =>
        HttpResponse.json(fail("UNAUTHORIZED", "x"), { status: 401 }),
      ),
    );

    await expect(apiClient.get(`${API}/alarms`)).rejects.toMatchObject({
      response: { status: 401 },
    });

    expect(useAuthStore.getState().token).toBeNull();
    expect(useAuthStore.getState().user).toBeNull();
    expect(navigateTo).toHaveBeenCalledWith("/login");
  });

  it("flags the user on 403 PASSWORD_CHANGE_REQUIRED without logging out", async () => {
    useAuthStore.setState({ token: "restricted", user: { username: "admin", role: "ADMIN" } });
    server.use(
      http.get(`${API}/alarms`, () =>
        HttpResponse.json(fail("PASSWORD_CHANGE_REQUIRED", "Password must be changed"), {
          status: 403,
        }),
      ),
    );

    await expect(apiClient.get(`${API}/alarms`)).rejects.toMatchObject({
      response: { status: 403 },
    });

    expect(useAuthStore.getState().token).toBe("restricted");
    expect(useAuthStore.getState().user?.mustChangePassword).toBe(true);
  });

  it("does not flag the user on other 403s", async () => {
    useAuthStore.setState({ token: "t", user: { username: "viewer", role: "VIEWER" } });
    server.use(
      http.get(`${API}/alarms`, () => HttpResponse.json(fail("FORBIDDEN", "no"), { status: 403 })),
    );

    await expect(apiClient.get(`${API}/alarms`)).rejects.toBeTruthy();

    expect(useAuthStore.getState().user?.mustChangePassword).toBeUndefined();
  });

  it("attaches X-FaultLens-Project to project requests without writing localStorage", async () => {
    const setItemSpy = vi.spyOn(Storage.prototype, "setItem");
    setActiveProjectId(42);
    let receivedHeader: string | null = null;
    server.use(
      http.get(`${API}/sources`, ({ request }) => {
        receivedHeader = request.headers.get(PROJECT_HEADER);
        return HttpResponse.json(ok([]));
      }),
    );

    await apiClient.get(`${API}/sources`);

    expect(receivedHeader).toBe("42");
    expect(setItemSpy).not.toHaveBeenCalled();
    expect(localStorage.length).toBe(0);
    setItemSpy.mockRestore();
  });

  it("omits X-FaultLens-Project on auth, account, settings, platform, workspaces and projects endpoints", async () => {
    setActiveProjectId(42);
    const seen: Record<string, string | null> = {};
    const paths = [
      "/auth/profile",
      "/workspaces",
      "/workspaces/10/projects",
      "/projects/101",
      "/platform/users",
      "/platform/settings",
      "/settings/notifications",
      "/settings/language",
    ];
    server.use(
      ...paths.map((path) =>
        http.get(`${API}${path}`, ({ request }) => {
          seen[path] = request.headers.get(PROJECT_HEADER);
          return HttpResponse.json(ok({}));
        }),
      ),
    );

    for (const path of paths) {
      await apiClient.get(`${API}${path}`);
    }

    for (const path of paths) {
      expect(seen[path], path).toBeNull();
    }
  });

  it("keeps project headers isolated across two separate module instances (per-tab memory)", async () => {
    const received: string[] = [];
    server.use(
      http.get(`${API}/sources`, ({ request }) => {
        received.push(request.headers.get(PROJECT_HEADER) ?? "missing");
        return HttpResponse.json(ok([]));
      }),
    );

    vi.resetModules();
    const tabA = await import("./client");
    vi.resetModules();
    const tabB = await import("./client");

    tabA.setActiveProjectId(101);
    tabB.setActiveProjectId(202);

    await tabA.apiClient.get(`${API}/sources`);
    await tabB.apiClient.get(`${API}/sources`);
    await tabA.apiClient.get(`${API}/sources`);

    expect(received).toEqual(["101", "202", "101"]);
    expect(localStorage.length).toBe(0);

    tabA.setActiveProjectId(null);
    tabB.setActiveProjectId(null);
  });

  it("never overwrites a project header that is already set", async () => {
    setActiveProjectId(202);
    let receivedHeader: string | null = null;
    server.use(
      http.get(`${API}/sources`, ({ request }) => {
        receivedHeader = request.headers.get(PROJECT_HEADER);
        return HttpResponse.json(ok([]));
      }),
    );

    await apiClient.get(`${API}/sources`, { headers: { [PROJECT_HEADER]: "101" } });

    expect(receivedHeader).toBe("101");
  });

  it("replays a request after a token refresh with the project it was created for", async () => {
    useAuthStore.setState({ token: "expired", user: { username: "admin", role: "ADMIN" } });
    setActiveProjectId(101);
    const seen: Array<string | null> = [];
    server.use(
      http.post(`${API}/logs/groups/7/status`, ({ request }) => {
        seen.push(request.headers.get(PROJECT_HEADER));
        return seen.length === 1
          ? HttpResponse.json(fail("UNAUTHORIZED", "expired"), { status: 401 })
          : HttpResponse.json(ok({}));
      }),
      // The user switches to project B while the session is being renewed.
      http.post(Endpoints.AUTH.REFRESH, () => {
        setActiveProjectId(202);
        return HttpResponse.json(ok({ token: "fresh" }));
      }),
    );

    await apiClient.post(`${API}/logs/groups/7/status`, { status: "RESOLVED" });

    expect(seen).toEqual(["101", "101"]);
  });
});

describe("runInProject", () => {
  afterEach(() => {
    setActiveProjectId(null);
  });

  it("runs the call while its project is active", async () => {
    setActiveProjectId(101);

    await expect(runInProject(101, () => Promise.resolve("sent"))).resolves.toBe("sent");
  });

  it("cancels the call without running it once another project is active", async () => {
    setActiveProjectId(202);
    const call = vi.fn(() => Promise.resolve("sent"));

    await expect(runInProject(101, call)).rejects.toMatchObject({ code: "ERR_CANCELED" });
    expect(call).not.toHaveBeenCalled();

    setActiveProjectId(null);
    await expect(runInProject(101, call)).rejects.toMatchObject({ code: "ERR_CANCELED" });
    expect(call).not.toHaveBeenCalled();
  });
});
