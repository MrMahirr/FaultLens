"use client";

import { useEffect, useState } from "react";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { useAuthHydrated } from "@/features/auth/hooks/useAuthHydrated";
import { refreshSessionResult } from "@/shared/api/session";

export type SessionStatus = "loading" | "authenticated" | "anonymous";

/**
 * Session state for route guards.
 *
 * The access token lives only in memory (P07), so after a page load the store knows the user
 * (persisted) but has no token yet: the session is restored with the HttpOnly refresh cookie
 * before the page renders. "anonymous" means there is nothing to restore (or it failed).
 */
export function useSession(): SessionStatus {
  return useSessionRestore().status;
}

export interface SessionRestore {
  status: SessionStatus;
  /**
   * Why the restore failed: "expired" is the server's final word (the session was revoked or timed
   * out), "unavailable" only that it could not be asked. Null while nothing failed.
   */
  failure: "expired" | "unavailable" | null;
}

/** {@link useSession} plus the reason a restore failed, for pages that must tell the two apart. */
export function useSessionRestore(): SessionRestore {
  const hydrated = useAuthHydrated();
  const token = useAuthStore((state) => state.token);
  const hasUser = useAuthStore((state) => state.user !== null);
  const [failure, setFailure] = useState<SessionRestore["failure"]>(null);

  useEffect(() => {
    if (!hydrated || token || !hasUser) return;
    let active = true;
    void refreshSessionResult().then((result) => {
      if (active && result.token === null) setFailure(result.expired ? "expired" : "unavailable");
    });
    return () => {
      active = false;
    };
  }, [hydrated, token, hasUser]);

  if (!hydrated) return { status: "loading", failure };
  if (token) return { status: "authenticated", failure };
  if (hasUser && failure === null) return { status: "loading", failure };
  return { status: "anonymous", failure };
}
