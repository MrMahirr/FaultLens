import type { QueryClient } from "@tanstack/react-query";
import { setActiveProjectId } from "@/shared/api/client";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { clearLastUsedProject } from "@/features/workspaces/hooks/lastProject";

/**
 * Clears every piece of client-side session state (active project header, remembered last project,
 * auth store + session marker cookies, and optional React Query cache).
 *
 * Used when the server has already ended the session (revoke-all sessions, account deletion,
 * deletion confirmation) as well as alongside `revokeSession()` on explicit sign-out.
 */
export function clearLocalSession(queryClient?: QueryClient): void {
  setActiveProjectId(null);
  clearLastUsedProject();
  useAuthStore.getState().logout();
  queryClient?.clear();
}
