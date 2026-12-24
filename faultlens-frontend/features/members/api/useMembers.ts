"use client";

import { useMutation, useQuery, type QueryClient } from "@tanstack/react-query";
import { useUserId } from "@/features/auth/hooks/useUserId";
import { workspaceKeys } from "@/features/workspaces/api/useWorkspacesQuery";
import { useWorkspaceQueryClient } from "@/features/workspaces/providers/ProjectProvider";
import { useRefreshWhenAccessLost } from "../hooks/useRefreshWhenAccessLost";
import { scopesToRefreshAfter, type RefreshScope } from "../lib/errors";
import { withoutSecretsInErrors } from "../lib/scrubSecrets";
import { InvitationApi } from "./invitationApi";
import { MemberApi } from "./memberApi";
import type {
  CreateInvitationInput,
  CreateStaffInput,
  ResetMemberPasswordInput,
  UpdateMemberInput,
} from "../types/member.types";

/**
 * Query keys live under the workspace list's key (per user), so what a workspace change
 * invalidates (a role, the type, the list itself) reaches the members and invitations too, and
 * leaving a workspace can drop everything of it in one go.
 */
export const memberKeys = {
  members: (userId: string, workspaceId: number) =>
    [...workspaceKeys.list(userId), "members", workspaceId] as const,
  invitations: (userId: string, workspaceId: number) =>
    [...workspaceKeys.list(userId), "invitations", workspaceId] as const,
};

export const useMembersQuery = (workspaceId: number, options?: { enabled?: boolean }) => {
  const userId = useUserId();
  const query = useQuery({
    queryKey: memberKeys.members(userId ?? "", workspaceId),
    queryFn: () => MemberApi.list(workspaceId),
    enabled: (options?.enabled ?? true) && userId !== null,
  });
  useRefreshWhenAccessLost(query);
  return query;
};

export const useInvitationsQuery = (workspaceId: number, options?: { enabled?: boolean }) => {
  const userId = useUserId();
  const query = useQuery({
    queryKey: memberKeys.invitations(userId ?? "", workspaceId),
    queryFn: () => InvitationApi.list(workspaceId),
    enabled: (options?.enabled ?? true) && userId !== null,
  });
  useRefreshWhenAccessLost(query);
  return query;
};

/** Drops what the client holds of a workspace the user left: members, invitations, nothing stale. */
export function forgetWorkspaceData(
  client: QueryClient,
  userId: string | null,
  workspaceId: number,
): void {
  if (userId === null) return;
  client.removeQueries({ queryKey: memberKeys.members(userId, workspaceId) });
  client.removeQueries({ queryKey: memberKeys.invitations(userId, workspaceId) });
}

type Scope = RefreshScope;

interface WriteOptions {
  /** The call carries a secret (a temporary password): the mutation cache must not keep it. */
  secret?: boolean;
}

/**
 * A write on one workspace's members or invitations. It runs on the client that owns the
 * workspace list and refreshes what it changed. A mutation that carries a temporary password is
 * not kept after it settles (`gcTime: 0`); the password is also never part of a result or a key.
 */
function useWorkspaceWrite<TVariables extends { workspaceId: number }, TResult>(
  mutationFn: (variables: TVariables) => Promise<TResult>,
  scopes: Scope[],
  options?: WriteOptions,
) {
  const client = useWorkspaceQueryClient();
  const userId = useUserId();
  const refresh = async (wanted: Scope[], workspaceId: number): Promise<void> => {
    if (userId === null) return;
    const queryKeys: Record<Scope, readonly unknown[]> = {
      members: memberKeys.members(userId, workspaceId),
      invitations: memberKeys.invitations(userId, workspaceId),
      workspaces: workspaceKeys.all,
    };
    await Promise.all([
      ...wanted.map((scope) => client.invalidateQueries({ queryKey: queryKeys[scope] })),
      // Members and invitations both count toward the member limit.
      client.invalidateQueries({ queryKey: workspaceKeys.usage(userId, workspaceId) }),
    ]);
  };
  return useMutation(
    {
      // Never repeated by the client: these are not idempotent (a second "create" is refused as
      // taken, a second "transfer" as forbidden, a second "resend" mails again).
      retry: false,
      mutationFn: options?.secret
        ? (variables: TVariables) => withoutSecretsInErrors(() => mutationFn(variables))
        : mutationFn,
      gcTime: options?.secret ? 0 : undefined,
      onSuccess: (_result, variables) => refresh(scopes, variables.workspaceId),
      // A refusal can prove a list out of date (the member is already gone): reload it.
      onError: (error, variables) => refresh(scopesToRefreshAfter(error), variables.workspaceId),
    },
    client,
  );
}

export const useCreateStaffMutation = () =>
  useWorkspaceWrite(
    ({ workspaceId, input }: { workspaceId: number; input: CreateStaffInput }) =>
      MemberApi.createStaff(workspaceId, input),
    ["members"],
    { secret: true },
  );

export const useUpdateMemberMutation = () =>
  useWorkspaceWrite(
    ({
      workspaceId,
      userId,
      input,
    }: {
      workspaceId: number;
      userId: number;
      input: UpdateMemberInput;
    }) => MemberApi.update(workspaceId, userId, input),
    // Demoting an admin can leave their invitations without a manager behind them.
    ["members", "invitations"],
  );

export const useRemoveMemberMutation = () =>
  useWorkspaceWrite(
    ({ workspaceId, userId }: { workspaceId: number; userId: number }) =>
      MemberApi.remove(workspaceId, userId),
    // Their open invitations lose their inviter (INVITER_REMOVED).
    ["members", "invitations"],
  );

export const useResetMemberPasswordMutation = () =>
  useWorkspaceWrite(
    ({
      workspaceId,
      userId,
      input,
    }: {
      workspaceId: number;
      userId: number;
      input: ResetMemberPasswordInput;
    }) => MemberApi.resetPassword(workspaceId, userId, input),
    ["members"],
    { secret: true },
  );

/** The caller becomes an admin: their role (and the list everybody reads) changes too. */
export const useTransferOwnershipMutation = () =>
  useWorkspaceWrite(
    ({ workspaceId, userId }: { workspaceId: number; userId: number }) =>
      MemberApi.transferOwnership(workspaceId, { userId }),
    ["members", "workspaces"],
  );

/** Personal to company: the workspace list carries the type. */
export const useConvertToCompanyMutation = () =>
  useWorkspaceWrite(
    ({ workspaceId }: { workspaceId: number }) => MemberApi.convertToCompany(workspaceId),
    ["workspaces"],
  );

export const useCreateInvitationMutation = () =>
  useWorkspaceWrite(
    ({ workspaceId, input }: { workspaceId: number; input: CreateInvitationInput }) =>
      InvitationApi.create(workspaceId, input),
    ["invitations"],
  );

export const useResendInvitationMutation = () =>
  useWorkspaceWrite(
    ({ workspaceId, invitationId }: { workspaceId: number; invitationId: number }) =>
      InvitationApi.resend(workspaceId, invitationId),
    ["invitations"],
  );

export const useRevokeInvitationMutation = () =>
  useWorkspaceWrite(
    ({ workspaceId, invitationId }: { workspaceId: number; invitationId: number }) =>
      InvitationApi.revoke(workspaceId, invitationId),
    ["invitations"],
  );
