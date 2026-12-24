"use client";

import { useEffect, useRef } from "react";
import { useQueryClient } from "@tanstack/react-query";
import type { SessionRestore } from "@/features/auth/hooks/useSession";
import { clearLocalSessionKeepingInvite } from "@/features/auth/lib/localSession";
import { readPendingInvite } from "@/features/auth/lib/pendingInvite";
import { useAuthStore } from "@/features/auth/store/auth.store";

/**
 * A reload under an invitation link found the old session ended on the server (revoked or timed
 * out), while the marker cookie and the remembered user still claim it: the sign-in page would be
 * bounced back by the proxy and the route guard would sign out, forgetting the invitation. So the
 * stale local session is dropped here, at once, and the invitation kept. Only the server's final
 * word counts; a network error leaves the session alone.
 *
 * It acts once per failure, and never on a live session (the person may have registered or signed
 * in since: the failure of the old session stays on record). The invitation is kept only if it is
 * still stored at that moment: a preview that already found the link dead has removed it.
 */
export function useDropExpiredSession(failure: SessionRestore["failure"], token: string | null) {
  const queryClient = useQueryClient();
  const tokenRef = useRef(token);
  useEffect(() => {
    tokenRef.current = token;
  }, [token]);

  useEffect(() => {
    if (failure !== "expired") return;
    if (useAuthStore.getState().token !== null) return;
    const current = tokenRef.current;
    const stillStored = current !== null && readPendingInvite() === current;
    clearLocalSessionKeepingInvite(stillStored ? current : null, queryClient);
  }, [failure, queryClient]);
}
