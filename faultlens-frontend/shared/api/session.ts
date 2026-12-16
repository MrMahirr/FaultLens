import axios from "axios";
import { storeSessionFromToken, useAuthStore } from "@/features/auth/store/auth.store";
import { Endpoints } from "@/shared/api/endpoints";

/**
 * Session renewal (P07).
 *
 * The access token lives 15 minutes. The refresh token is an HttpOnly cookie scoped to
 * /api/v1/auth that this code never sees: the browser sends it with `withCredentials`, the
 * backend rotates it and returns a new access token.
 *
 * Single flight: many requests can fail with 401 at once (dashboard queries); they all wait for
 * the same refresh. Refresh tokens are single-use, so parallel refreshes would log the user out.
 */
export interface RefreshSessionOptions {
  /**
   * Opt-in session bootstrap: allow writing a session from the refresh response even when the auth
   * store has no user (used only by OAuthCallbackPanel). Without it, a refresh that resolves after
   * logout is ignored so it cannot resurrect an ended session.
   */
  adopt?: boolean;
}

interface InFlightRefresh {
  promise: Promise<string | null>;
  adopt: boolean;
}

let inFlight: InFlightRefresh | null = null;

/** Endpoints whose 401 means "bad credentials", never "access token expired". */
export function isAuthEndpoint(url: string | undefined): boolean {
  return (
    !!url &&
    [
      Endpoints.AUTH.CONFIG,
      Endpoints.AUTH.REGISTER,
      Endpoints.AUTH.VERIFY_EMAIL,
      Endpoints.AUTH.RESEND_VERIFICATION,
      Endpoints.AUTH.CONFIRM_EMAIL,
      Endpoints.AUTH.FORGOT_PASSWORD,
      Endpoints.AUTH.RESET_PASSWORD,
      Endpoints.AUTH.LOGIN,
      Endpoints.AUTH.REFRESH,
      Endpoints.AUTH.LOGOUT,
    ].some((endpoint) => url.startsWith(endpoint))
  );
}

/** A new access token, or null when the session is over (the store is then logged out). */
export function refreshSession(options?: RefreshSessionOptions): Promise<string | null> {
  if (inFlight) {
    if (options?.adopt) {
      inFlight.adopt = true;
    }
    return inFlight.promise;
  }

  const entry: InFlightRefresh = {
    adopt: Boolean(options?.adopt),
    promise: Promise.resolve(null),
  };

  entry.promise = axios
    .post(Endpoints.AUTH.REFRESH, null, { withCredentials: true, timeout: 10_000 })
    .then((response) => {
      const data = response.data?.data;
      const token: string | undefined = data?.token;
      if (!token) return null;

      const { user, login } = useAuthStore.getState();
      if (!user && !entry.adopt) return null;

      if (entry.adopt) {
        const rawMustChange = data?.must_change_password ?? data?.mustChangePassword;
        const mustChangePassword = typeof rawMustChange === "boolean" ? rawMustChange : undefined;
        storeSessionFromToken(token, { mustChangePassword, preserveUser: user });
      } else if (user) {
        login(token, user);
      }

      return token;
    })
    .catch(() => null)
    .finally(() => {
      if (inFlight === entry) {
        inFlight = null;
      }
    });

  inFlight = entry;
  return entry.promise;
}

/** Revokes the refresh cookie server-side; best effort (the local session ends regardless). */
export function revokeSession(): void {
  void axios
    .post(Endpoints.AUTH.LOGOUT, null, { withCredentials: true, timeout: 5_000 })
    .catch(() => undefined);
}
