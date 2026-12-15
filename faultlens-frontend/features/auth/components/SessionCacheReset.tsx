"use client";

import { useEffect } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { clearLastUsedProject } from "@/features/workspaces/hooks/lastProject";
import { useAuthStore } from "../store/auth.store";

/**
 * Drops what belongs to the previous user when the session ends or another user signs in: the
 * root query cache (workspaces and project list included) and the remembered project. Watching the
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
        }
      }),
    [client],
  );

  return null;
}
