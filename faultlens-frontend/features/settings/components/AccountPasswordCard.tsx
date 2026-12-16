"use client";

import { useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { AlertTriangle, CheckCircle2, KeyRound, Mail, Shield } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { ChangePasswordForm } from "@/features/auth/components/ChangePasswordForm";
import { useRequestPasswordSetupMutation } from "@/features/auth/api/useAccount";
import { profileKeys } from "@/features/auth/api/useProfile";
import type { ProfileResponse } from "@/features/auth/api/authApi";
import { getApiErrorCode, getApiErrorMessage, getApiRetryAfterSeconds } from "@/shared/api/errors";

interface AccountPasswordCardProps {
  profile: ProfileResponse | undefined;
  fallbackUsername: string;
  isLoading: boolean;
}

/**
 * Password section:
 * - Accounts with a local password reuse `ChangePasswordForm`.
 * - Passwordless (Google-only) accounts get a "Set a password" action calling
 *   `POST /auth/password/setup`, handling 202, 409 `PASSWORD_ALREADY_SET`, and 429 `Retry-After`.
 */
export function AccountPasswordCard({
  profile,
  fallbackUsername,
  isLoading,
}: AccountPasswordCardProps) {
  const t = useTranslations("settings.account");
  const queryClient = useQueryClient();
  const setupMutation = useRequestPasswordSetupMutation();

  const [setupSent, setSetupSent] = useState(false);
  const [setupError, setSetupError] = useState<string | null>(null);

  const hasPassword = profile?.hasPassword ?? true;
  const username = profile?.username ?? fallbackUsername;

  const handleRequestSetup = async () => {
    setSetupError(null);
    setSetupSent(false);
    try {
      await setupMutation.mutateAsync();
      setSetupSent(true);
      toast.success(t("passwordSetup.sent"));
    } catch (err) {
      const code = getApiErrorCode(err);
      const retryAfter = getApiRetryAfterSeconds(err);
      if (code === "PASSWORD_ALREADY_SET") {
        const msg = t("passwordSetup.alreadySet");
        setSetupError(msg);
        toast.error(msg);
        void queryClient.invalidateQueries({ queryKey: profileKeys.all });
      } else if (code === "RATE_LIMITED" || code === "LOGIN_LOCKED" || retryAfter !== undefined) {
        const msg =
          retryAfter !== undefined
            ? t("passwordSetup.rateLimitedRetryAfter", { seconds: retryAfter })
            : t("passwordSetup.rateLimited");
        setSetupError(msg);
        toast.error(msg);
      } else if (code === "PASSWORD_RESET_DISABLED" || code === "EMAIL_VERIFICATION_DISABLED") {
        const msg = t("passwordSetup.disabled");
        setSetupError(msg);
        toast.error(msg);
      } else if (code === "EMAIL_NOT_VERIFIED") {
        const msg = t("passwordSetup.emailNotVerified");
        setSetupError(msg);
        toast.error(msg);
      } else {
        const msg = getApiErrorMessage(err, t("passwordSetup.failed"));
        setSetupError(msg);
        toast.error(msg);
      }
    }
  };

  return (
    <section
      id="account-password"
      className="card scroll-mt-20"
      aria-labelledby="account-password-title"
    >
      <div className="panel-h">
        <h3 id="account-password-title" className="h3 row">
          <Shield size={15} className="t3" aria-hidden="true" />
          {t("security")}
        </h3>
      </div>

      <div className="p-4 stack gap-4">
        {isLoading ? (
          <div className="stack" aria-hidden="true">
            <div className="skel h-[58px]" />
            <div className="skel h-[58px]" />
            <div className="skel h-[58px]" />
          </div>
        ) : hasPassword ? (
          <ChangePasswordForm
            username={username}
            fullWidth={false}
            submitSize="md"
            onSuccess={() => toast.success(t("passwordSaved"))}
          />
        ) : (
          <div className="stack gap-4">
            <p className="small t2">{t("passwordSetup.description")}</p>

            {setupSent && (
              <div className="banner c-ok" role="status" aria-live="polite">
                <CheckCircle2 size={14} aria-hidden="true" />
                <p className="xs">{t("passwordSetup.sent")}</p>
              </div>
            )}

            {setupError && (
              <div className="banner c-crit" role="alert">
                <AlertTriangle size={14} aria-hidden="true" />
                <p className="xs">{setupError}</p>
              </div>
            )}

            <div>
              <Button
                type="button"
                variant="primary"
                loading={setupMutation.isPending}
                icon={
                  setupSent ? (
                    <Mail size={15} aria-hidden="true" />
                  ) : (
                    <KeyRound size={15} aria-hidden="true" />
                  )
                }
                onClick={() => void handleRequestSetup()}
              >
                {setupMutation.isPending ? t("passwordSetup.sending") : t("passwordSetup.button")}
              </Button>
            </div>
          </div>
        )}
      </div>
    </section>
  );
}
