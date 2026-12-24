"use client";

import { useEffect } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { clearLastUsedProject } from "@/features/workspaces/hooks/lastProject";
import {
  clearAllRecentProjects,
  clearRecentProjects,
} from "@/features/workspaces/lib/recentProjects";
import { decodeJwt } from "@/shared/lib/jwt";
import { useAuthStore } from "../store/auth.store";

/**
 * Drops what belongs to the previous user when the session ends or another user signs in: the
 * root query cache (workspaces and project list included), the remembered project and the
 * recently used projects of the previous account. Watching the
 * store, rather than each logout button, covers every path: menu, expired token, password page.
 * Mounted once, inside the root QueryClient.
 */
export function SessionCacheReset() {
  const client = useQueryClient();

  useEffect(
    () =>
      useAuthStore.subscribe((state, previous) => {
        // Not on the first hydration (no previous user), only when someone is replaced or leaves.
        if (previous.user && previous.user.username !== state.user?.username) {
          client.clear();
          clearLastUsedProject();
          // The recents are keyed by the account id (the token's sub) of the user who leaves. Without
          // a token (it was gone before the session ended) the id is unknown: clear them all.
          const leaving = previous.token ? (decodeJwt(previous.token)?.sub ?? null) : null;
          if (leaving) clearRecentProjects(leaving);
          else clearAllRecentProjects();
        }
      }),
    [client],
  );

  return null;
}
