import { useQuery } from "@tanstack/react-query";
import { AuthApi, type EmailChangePreviewResponse } from "./authApi";

/**
 * What a pending e-mail change link is about (`POST /auth/email/change/preview`). Read-only: it
 * never consumes the token, so it is safe to call on page load (unlike the confirm/cancel POSTs).
 */
export function useEmailChangePreviewQuery(token: string | null) {
  return useQuery<EmailChangePreviewResponse>({
    queryKey: ["auth", "email-change-preview", token],
    queryFn: () => AuthApi.previewEmailChange({ token: token ?? "" }),
    enabled: token !== null,
    retry: false,
    staleTime: Number.POSITIVE_INFINITY,
    gcTime: 0,
  });
}
