import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { useUserId } from "@/features/auth/hooks/useUserId";
import {
  AccountApi,
  type AccountIdentitiesResponse,
  type ConfirmDeleteAccountRequest,
  type DeleteAccountRequest,
  type LinkGoogleRequest,
} from "./accountApi";
import { AuthApi } from "./authApi";
import { profileKeys } from "./useProfile";

export const accountKeys = {
  all: ["account"] as const,
  identities: (userKey: string) => [...accountKeys.all, "identities", userKey] as const,
};

export function useAccountIdentitiesQuery(options?: { enabled?: boolean }) {
  const userId = useUserId();
  const hasToken = useAuthStore((state) => state.token !== null);
  const username = useAuthStore((state) => state.user?.username ?? "");
  const userKey = userId ?? username;

  return useQuery<AccountIdentitiesResponse>({
    queryKey: accountKeys.identities(userKey),
    queryFn: AccountApi.listIdentities,
    enabled: (options?.enabled ?? true) && hasToken && userKey.length > 0,
  });
}

export function useStartGoogleLinkMutation() {
  return useMutation({
    mutationFn: (data: LinkGoogleRequest) => AccountApi.startGoogleLink(data),
  });
}

export function useUnlinkGoogleMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: () => AccountApi.unlinkGoogle(),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: accountKeys.all });
      void queryClient.invalidateQueries({ queryKey: profileKeys.all });
    },
  });
}

export function useRequestPasswordSetupMutation() {
  return useMutation({
    mutationFn: () => AuthApi.requestPasswordSetup(),
  });
}

export function useRevokeAllSessionsMutation() {
  return useMutation({
    mutationFn: () => AuthApi.revokeAllSessions(),
  });
}

export function useDeleteAccountMutation() {
  return useMutation({
    mutationFn: (data: DeleteAccountRequest) => AccountApi.deleteAccount(data),
  });
}

export function useConfirmAccountDeletionMutation() {
  return useMutation({
    mutationFn: (data: ConfirmDeleteAccountRequest) => AccountApi.confirmAccountDeletion(data),
  });
}
