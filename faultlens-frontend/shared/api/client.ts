import axios, { CanceledError } from "axios";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { snakeToCamel, camelToSnake } from "@/shared/lib/caseTransform";
import { getApiErrorCode } from "@/shared/api/errors";
import { isSessionExpired401, refreshSessionResult } from "@/shared/api/session";
import { navigateTo } from "@/shared/lib/navigation";

declare module "axios" {
  interface InternalAxiosRequestConfig {
    /** Set once a 401 has triggered a refresh, so a request is replayed at most once. */
    _retried?: boolean;
  }
  interface AxiosRequestConfig {
    /**
     * Send the request without the Authorization header, whoever is signed in: public endpoints
     * (an invitation preview or registration) must not be judged by a session that may be
     * restricted (a must-change-password token is refused everywhere else with 403).
     */
    skipAuth?: boolean;
    /**
     * Takes over the end of the session for this request: when the server has definitively ended
     * it (a 401 that renewing cannot fix), this runs instead of "log out and go to /login", so the
     * page can end the session itself and stay where it is. A renewal that merely could not reach
     * the server is not an end: the request fails and the session stays.
     */
    onSessionExpired?: () => void;
  }
}

export const PROJECT_HEADER = "X-FaultLens-Project";

/**
 * Paths that are user- or platform-scoped and must never carry X-FaultLens-Project.
 * Mirrors the backend's ProjectPaths.WITHOUT_PROJECT.
 */
const PROJECTLESS_PREFIXES = [
  "/api/v1/auth",
  "/api/v1/account",
  "/api/v1/workspaces",
  "/api/v1/projects",
  "/api/v1/invitations",
  "/api/v1/platform",
  "/api/v1/settings",
] as const;

/**
 * Active project id kept strictly in per-tab module memory — never written to localStorage so
 * two browser tabs on different projects never overwrite each other's header.
 */
let activeProjectId: number | null = null;

export function setActiveProjectId(projectId: number | null): void {
  activeProjectId = projectId;
}

export function getActiveProjectId(): number | null {
  return activeProjectId;
}

export function clearActiveProjectIdIf(projectId: number): void {
  if (activeProjectId === projectId) {
    activeProjectId = null;
  }
}

/**
 * Runs `call` only while `projectId` is still the active project; otherwise the call is cancelled
 * without touching the network. A query or mutation belongs to the project it was created in, so a
 * retry or a late callback (undo) of project A must never go out with project B's header.
 */
export function runInProject<T>(projectId: number, call: () => Promise<T>): Promise<T> {
  if (activeProjectId !== projectId) {
    return Promise.reject(new CanceledError("The project changed before the request was sent"));
  }
  return call();
}

export function isProjectlessEndpoint(url: string | undefined): boolean {
  if (!url) return false;
  try {
    const { pathname } = new URL(url, "http://localhost");
    return PROJECTLESS_PREFIXES.some(
      (prefix) => pathname === prefix || pathname.startsWith(`${prefix}/`),
    );
  } catch {
    return false;
  }
}

/**
 * Axios API client instance.
 * - Request interceptor: attaches Bearer token, per-tab X-FaultLens-Project header on
 *   project-scoped endpoints (never overwriting one already set), and converts request bodies to
 *   snake_case.
 * - Response interceptor: converts response bodies to camelCase; on 401 refreshes the session
 *   once and replays the request, otherwise logs out and redirects to /login.
 */
export const apiClient = axios.create({
  headers: { "Content-Type": "application/json" },
  timeout: 10_000,
  // Sends the HttpOnly refresh cookie to /auth/* (login, refresh, password change set it).
  withCredentials: true,
});

// ── Request Interceptor ─────────────────────────────────────
apiClient.interceptors.request.use(
  (config) => {
    const token = useAuthStore.getState().token;

    if (token && !config.skipAuth) {
      config.headers.Authorization = `Bearer ${token}`;
    }

    // A header that is already set stays: it was bound when the request was created, and a
    // replay after a token refresh must still belong to that project even if the user moved on.
    if (
      activeProjectId !== null &&
      !config.headers.has(PROJECT_HEADER) &&
      !isProjectlessEndpoint(config.url)
    ) {
      config.headers.set(PROJECT_HEADER, String(activeProjectId));
    }

    // camelCase → snake_case (backend @JsonNaming SnakeCaseStrategy bekliyor)
    if (config.data && typeof config.data === "object") {
      config.data = camelToSnake(config.data);
    }

    return config;
  },
  (error) => Promise.reject(error),
);

// ── Response Interceptor ────────────────────────────────────
apiClient.interceptors.response.use(
  (response) => {
    // snake_case → camelCase (backend @JsonNaming SnakeCaseStrategy döndürüyor)
    if (response.data) {
      response.data = snakeToCamel(response.data);
    }
    return response;
  },
  async (error) => {
    // Backend blocks every endpoint except the password-change flow until the
    // user replaces a bootstrap/default password. Setting the flag is enough:
    // the dashboard layout reacts to it and routes to /change-password.
    if (
      error.response?.status === 403 &&
      error.response?.data?.error?.code === "PASSWORD_CHANGE_REQUIRED"
    ) {
      const { user, updateUser } = useAuthStore.getState();
      if (user && !user.mustChangePassword) {
        updateUser({ mustChangePassword: true });
      }
    }

    const original = error.config;
    if (
      error.response?.status === 401 &&
      original &&
      isSessionExpired401(original.url, getApiErrorCode(error))
    ) {
      // Access token expired (15 min): renew once, then replay the request.
      if (!original._retried && useAuthStore.getState().token) {
        original._retried = true;
        const renewal = await refreshSessionResult();
        if (renewal.token !== null) {
          original.headers.Authorization = `Bearer ${renewal.token}`;
          return apiClient(original);
        }
        if (original.onSessionExpired && !renewal.expired) return Promise.reject(error);
      }

      if (original.onSessionExpired) {
        original.onSessionExpired();
      } else {
        setActiveProjectId(null);
        useAuthStore.getState().logout();
        navigateTo("/login");
      }
    }
    return Promise.reject(error);
  },
);
