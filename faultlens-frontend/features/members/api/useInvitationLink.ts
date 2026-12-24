"use client";

import { useMutation, useQueryClient } from "@tanstack/react-query";
import type { LoginResponse } from "@/features/auth/api/authApi";
import { workspaceKeys } from "@/features/workspaces/api/useWorkspacesQuery";
import type { Workspace } from "@/features/workspaces/types/workspace.types";
import { clearLocalSessionKeepingInvite } from "@/features/auth/lib/localSession";
import { clearPendingInvite } from "@/features/auth/lib/pendingInvite";
import { withoutSecretsInErrors } from "../lib/scrubSecrets";
import { InvitationLinkApi } from "./invitationApi";

/**
 * The signed-in account accepts the invitation. The token is read from the closure, not passed as
 * variables, and a failure leaves without the request body (it holds the token), so the mutation
 * cache never keeps it. Never repeated by the client (`retry: false`): a second try of a call that
 * worked would be refused as "already a member". If the session turns out to be over, the person is
 * signed out locally and stays on the page with the invitation kept. On success the remembered token is dropped and the
 * workspace list (which now has the new workspace) is refreshed.
 */
export function useAcceptInvitation(token: string) {
  const client = useQueryClient();
  return useMutation({
    retry: false,
    gcTime: 0,
    mutationFn: (): Promise<Workspace> =>
      withoutSecretsInErrors(() =>
        // A session the server has ended: end it here as well, and keep this invitation for the
        // next sign-in (the client's usual "log out and go to /login" would forget it).
        InvitationLinkApi.accept(token, () => clearLocalSessionKeepingInvite(token, client)),
      ),
    onSuccess: async () => {
      clearPendingInvite();
      await client.invalidateQueries({ queryKey: workspaceKeys.all });
    },
  });
}

interface RegisterVariables {
  username: string;
  password: string;
  locale?: string;
}

/**
 * Makes the account of the invited address, which joins. The variables carry the password, so the
 * mutation is dropped as soon as it settles (`gcTime: 0`), a failure leaves without the request body
 * and the caller resets it. Never repeated (`retry: false`): the server has made the account once
 * it answered, and the used token would only be refused. The call signs nothing in: the caller does
 * that (useInviteFlow), and then looks for the workspace.
 */
export function useRegisterInvited(token: string) {
  return useMutation({
    retry: false,
    gcTime: 0,
    mutationFn: ({ username, password, locale }: RegisterVariables): Promise<LoginResponse> =>
      withoutSecretsInErrors(() =>
        InvitationLinkApi.register({ token, username, password, ...(locale ? { locale } : {}) }),
      ),
  });
}
