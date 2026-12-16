import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import {
  AuthApi,
  type ChangePasswordRequest,
  type ConfirmEmailRequest,
  type ForgotPasswordRequest,
  type LoginRequest,
  type LoginResponse,
  type RegisterRequest,
  type ResendVerificationRequest,
  type ResetPasswordRequest,
  type VerifyEmailRequest,
} from "./authApi";
import { storeSessionFromToken, useAuthStore } from "@/features/auth/store/auth.store";
import { profileKeys } from "./useProfile";
import { getApiErrorCode, getApiErrorMessage } from "@/shared/api/errors";

export class AuthRequestError extends Error {
  readonly code?: string;

  constructor(message: string, code?: string) {
    super(message);
    this.name = "AuthRequestError";
    this.code = code;
  }
}

function storeLoginResponse(data: LoginResponse) {
  storeSessionFromToken(data.token, { mustChangePassword: data.mustChangePassword });
}

export const useLoginMutation = () => {
  const t = useTranslations("auth.login");

  return useMutation({
    mutationFn: async (data: LoginRequest) => {
      try {
        return await AuthApi.login(data);
      } catch (error) {
        // Surface the backend message (e.g. "Invalid username or password") instead of
        // axios' generic "Request failed with status code 401", preserving error.code.
        throw new AuthRequestError(getApiErrorMessage(error, t("invalid")), getApiErrorCode(error));
      }
    },
    onSuccess: storeLoginResponse,
  });
};

export const useRegisterMutation = () => {
  return useMutation({
    mutationFn: (data: RegisterRequest) => AuthApi.register(data),
  });
};

export const useVerifyEmailMutation = () => {
  return useMutation({
    mutationFn: (data: VerifyEmailRequest) => AuthApi.verifyEmail(data),
    onSuccess: storeLoginResponse,
  });
};

export const useResendVerificationMutation = () => {
  return useMutation({
    mutationFn: (data: ResendVerificationRequest) => AuthApi.resendVerification(data),
  });
};

export const useRequestEmailVerificationMutation = () => {
  return useMutation({
    mutationFn: () => AuthApi.requestEmailVerification(),
  });
};

export const useConfirmEmailMutation = () => {
  return useMutation({
    mutationFn: (data: ConfirmEmailRequest) => AuthApi.confirmEmail(data),
  });
};

export const useConfirmEmailChangeMutation = () => {
  return useMutation({
    mutationFn: (data: ConfirmEmailRequest) => AuthApi.confirmEmailChange(data),
  });
};

export const useCancelEmailChangeMutation = () => {
  return useMutation({
    mutationFn: (data: ConfirmEmailRequest) => AuthApi.cancelEmailChangeByToken(data),
  });
};

export const useForgotPasswordMutation = () => {
  return useMutation({
    mutationFn: (data: ForgotPasswordRequest) => AuthApi.forgotPassword(data),
  });
};

export const useResetPasswordMutation = () => {
  return useMutation({
    mutationFn: (data: ResetPasswordRequest) => AuthApi.resetPassword(data),
  });
};

/**
 * Changes the current user's password and swaps in the fresh token returned by
 * the backend (the old one may still carry the password-change restriction).
 */
export const useChangePasswordMutation = () => {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: (data: ChangePasswordRequest) => AuthApi.changePassword(data),
    onSuccess: (data: LoginResponse) => {
      const { user, login } = useAuthStore.getState();
      if (user) {
        login(data.token, { ...user, mustChangePassword: data.mustChangePassword });
      }
      // The cached profile (password flags, pending state) is stale once the password changed.
      void queryClient.invalidateQueries({ queryKey: profileKeys.all });
    },
  });
};
