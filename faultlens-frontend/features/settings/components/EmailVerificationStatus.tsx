"use client";

import { useState } from "react";
import { useTranslations } from "next-intl";
import toast from "react-hot-toast";
import { AlertCircle, CheckCircle2, Mail } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { AuthApi } from "@/features/auth/api/authApi";
import { getApiErrorCode, getApiErrorMessage } from "@/shared/api/errors";

interface EmailVerificationStatusProps {
  /** Whether the saved address has been confirmed (`email_verified_at` is set). */
  verified: boolean;
}

/**
 * Verification state of the saved e-mail address with a "send verification e-mail" action for
 * unverified ones (self-service password reset only mails verified addresses).
 */
export function EmailVerificationStatus({ verified }: EmailVerificationStatusProps) {
  const t = useTranslations("settings.account");
  const [sending, setSending] = useState(false);

  const send = async () => {
    setSending(true);
    try {
      await AuthApi.requestEmailVerification();
      toast.success(t("verificationSent"));
    } catch (err) {
      const code = getApiErrorCode(err);
      if (code === "EMAIL_VERIFICATION_DISABLED") {
        toast.error(t("verificationDisabled"));
      } else if (code === "RATE_LIMITED") {
        toast.error(t("verificationRateLimited"));
      } else {
        toast.error(getApiErrorMessage(err, t("verificationFailed")));
      }
    } finally {
      setSending(false);
    }
  };

  return (
    <>
      <div className="flex flex-wrap items-center justify-between gap-2 pt-0.5">
        <span
          className={
            verified
              ? "badge c-ok inline-flex items-center gap-1"
              : "badge c-warn inline-flex items-center gap-1"
          }
        >
          {verified ? (
            <CheckCircle2 size={12} aria-hidden="true" />
          ) : (
            <AlertCircle size={12} aria-hidden="true" />
          )}
          {verified ? t("emailVerified") : t("emailUnverified")}
        </span>
        {!verified && (
          <Button
            type="button"
            variant="secondary"
            size="sm"
            loading={sending}
            icon={<Mail size={14} aria-hidden="true" />}
            onClick={() => void send()}
          >
            {sending ? t("sendingVerification") : t("sendVerificationEmail")}
          </Button>
        )}
      </div>
      {!verified && <p className="xs t3">{t("emailUnverifiedHint")}</p>}
    </>
  );
}
