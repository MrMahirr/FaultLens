import type { QueryClient } from "@tanstack/react-query";
import { setActiveProjectId } from "@/shared/api/client";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { savePendingInvite } from "@/features/auth/lib/pendingInvite";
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

/**
 * Ends the local session but keeps the invitation being opened. Signing out forgets a stored
 * invitation (it is not for whoever signs in next), so this is for the two cases where the person
 * stays the same: switching account on the invitation page, and a session the server has already
 * ended (revoked, expired) under an invitation link. The invitation is stored again afterwards.
 */
export function clearLocalSessionKeepingInvite(
  inviteToken: string | null,
  queryClient?: QueryClient,
): void {
  clearLocalSession(queryClient);
  if (inviteToken) savePendingInvite(inviteToken);
}
