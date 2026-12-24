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

/**
 * How a renewal ended. `expired` is a definitive answer of the server (the refresh cookie is
 * revoked, expired or unknown: 401/403); anything else that went wrong (the network, a 5xx) says
 * nothing about the session, which may well still be alive.
 */
export type RefreshResult = { token: string } | { token: null; expired: boolean };

interface InFlightRefresh {
  promise: Promise<RefreshResult>;
  adopt: boolean;
}

let inFlight: InFlightRefresh | null = null;

/** Public auth/token endpoints whose 401 never means "access token expired". */
export function isAuthEndpoint(url: string | undefined): boolean {
  if (!url) return false;
  const publicAuthEndpoints = [
    Endpoints.AUTH.CONFIG,
    Endpoints.AUTH.REGISTER,
    Endpoints.AUTH.VERIFY_EMAIL,
    Endpoints.AUTH.RESEND_VERIFICATION,
    Endpoints.AUTH.CONFIRM_EMAIL,
    Endpoints.AUTH.CONFIRM_EMAIL_CHANGE,
    Endpoints.AUTH.PREVIEW_EMAIL_CHANGE,
    Endpoints.AUTH.CANCEL_EMAIL_CHANGE,
    Endpoints.AUTH.FORGOT_PASSWORD,
    Endpoints.AUTH.RESET_PASSWORD,
    Endpoints.AUTH.LOGIN,
    Endpoints.AUTH.REFRESH,
    Endpoints.AUTH.LOGOUT,
    Endpoints.ACCOUNT.DELETE_CONFIRM,
    Endpoints.INVITATIONS.PREVIEW,
    Endpoints.INVITATIONS.REGISTER,
  ];
  return publicAuthEndpoints.some((endpoint) => url.startsWith(endpoint));
}

/**
 * Whether a 401 response means the access token expired (triggering refresh-and-replay or logout).
 * A 401 with `error.code === "INVALID_CREDENTIALS"` is a wrong password on an authenticated
 * endpoint (e.g. `POST /account/delete`, `POST /account/identities/google`) and is never treated
 * as session expiry; any other 401 (e.g. `UNAUTHORIZED`) on those endpoints refreshes as usual.
 */
export function isSessionExpired401(
  url: string | undefined,
  errorCode: string | undefined,
): boolean {
  if (errorCode === "INVALID_CREDENTIALS") return false;
  return !isAuthEndpoint(url);
}

function isDefinitiveRefusal(error: unknown): boolean {
  const status = axios.isAxiosError(error) ? error.response?.status : undefined;
  return status === 401 || status === 403;
}

/** A new access token, or null when the session is over (the store is then logged out). */
export async function refreshSession(options?: RefreshSessionOptions): Promise<string | null> {
  return (await refreshSessionResult(options)).token;
}

/** Like {@link refreshSession}, but also says whether a failure is the server's final word. */
export function refreshSessionResult(options?: RefreshSessionOptions): Promise<RefreshResult> {
  if (inFlight) {
    if (options?.adopt) {
      inFlight.adopt = true;
    }
    return inFlight.promise;
  }

  const entry: InFlightRefresh = {
    adopt: Boolean(options?.adopt),
    promise: Promise.resolve<RefreshResult>({ token: null, expired: false }),
  };

  entry.promise = axios
    .post(Endpoints.AUTH.REFRESH, null, { withCredentials: true, timeout: 10_000 })
    .then((response) => {
      const data = response.data?.data;
      const token: string | undefined = data?.token;
      if (!token) return { token: null, expired: false };

      const { user, login } = useAuthStore.getState();
      if (!user && !entry.adopt) return { token: null, expired: false };

      if (entry.adopt) {
        const rawMustChange = data?.must_change_password ?? data?.mustChangePassword;
        const mustChangePassword = typeof rawMustChange === "boolean" ? rawMustChange : undefined;
        storeSessionFromToken(token, { mustChangePassword, preserveUser: user });
      } else if (user) {
        login(token, user);
      }

      return { token };
    })
    .catch((error: unknown): RefreshResult => ({
      token: null,
      expired: isDefinitiveRefusal(error),
    }))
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
