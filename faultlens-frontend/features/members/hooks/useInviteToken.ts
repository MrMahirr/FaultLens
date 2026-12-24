"use client";

import { useEffect, useState } from "react";
import { readTokenFromHash } from "@/features/auth/components/TokenPanelPrimitives";
import { readPendingInvite, savePendingInvite } from "@/features/auth/lib/pendingInvite";

/**
 * The token of the invitation link. It arrives in `#token=...`: it is read once, kept in
 * sessionStorage (with its time) so it survives signing in (password or Google, in this tab), and
 * removed from the address bar at once (history included). A link opened again later in the same
 * tab, without the fragment, still finds it there while it is fresh.
 *
 * A second link opened in this tab only changes the fragment (the page does not reload), so the hook
 * also listens for `hashchange`: the new token replaces the old one and the address is scrubbed again.
 * `initialToken` only sets where it starts (tests).
 */
export function useInviteToken(initialToken?: string | null): string | null {
  const [token, setToken] = useState<string | null>(() => {
    if (initialToken !== undefined) return initialToken;
    return readTokenFromHash() ?? readPendingInvite();
  });

  useEffect(() => {
    const takeFromAddress = () => {
      const fromHash = readTokenFromHash();
      if (!fromHash) return;
      savePendingInvite(fromHash);
      setToken(fromHash);
      window.history.replaceState(null, "", window.location.pathname + window.location.search);
    };
    takeFromAddress();
    window.addEventListener("hashchange", takeFromAddress);
    return () => window.removeEventListener("hashchange", takeFromAddress);
  }, []);

  return token;
}
