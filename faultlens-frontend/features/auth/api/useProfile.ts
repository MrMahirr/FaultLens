import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { AuthApi, type ProfileResponse, type UpdateProfileRequest } from "./authApi";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { useUserId } from "@/features/auth/hooks/useUserId";
import { decodeJwt } from "@/shared/lib/jwt";

export const profileKeys = {
  all: ["auth", "profile"] as const,
  detail: (userKey: string) => [...profileKeys.all, userKey] as const,
};

export function useProfileQuery(options?: { enabled?: boolean }) {
  const userId = useUserId();
  const hasToken = useAuthStore((state) => state.token !== null);
  const username = useAuthStore((state) => state.user?.username ?? "");
  const userKey = userId ?? username;
  return useQuery<ProfileResponse>({
    queryKey: profileKeys.detail(userKey),
    queryFn: AuthApi.getProfile,
    enabled: (options?.enabled ?? true) && hasToken && userKey.length > 0,
  });
}

export function useUpdateProfileMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (data: UpdateProfileRequest) => AuthApi.updateProfile(data),
    onSuccess: (profile) => {
      const { user, login, updateUser } = useAuthStore.getState();
      if (profile.token && user) {
        login(profile.token, {
          ...user,
          username: profile.username,
          email: profile.email ?? undefined,
        });
      } else {
        updateUser({
          username: profile.username,
          email: profile.email ?? undefined,
        });
      }
      const nextProfile: ProfileResponse = {
        username: profile.username,
        email: profile.email,
        role: profile.role,
        emailVerified: profile.emailVerified,
        locale: profile.locale,
        hasPassword: profile.hasPassword,
        emailPending: profile.emailPending ?? null,
      };
      const nextUserId = profile.token ? (decodeJwt(profile.token)?.sub ?? null) : null;
      const userKey = nextUserId ?? profile.username;
      if (userKey) {
        queryClient.setQueryData(profileKeys.detail(userKey), nextProfile);
      }
      // If the user was previously keyed by old username, keep all detail entries fresh.
      if (!nextUserId && user?.username && user.username !== profile.username) {
        queryClient.removeQueries({ queryKey: profileKeys.detail(user.username) });
      }
    },
  });
}

export function useCancelPendingEmailMutation() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: () => AuthApi.cancelPendingEmail(),
    onSuccess: () => {
      queryClient.setQueriesData<ProfileResponse>({ queryKey: profileKeys.all }, (current) =>
        current ? { ...current, emailPending: null } : current,
      );
      void queryClient.invalidateQueries({ queryKey: profileKeys.all });
    },
  });
}
