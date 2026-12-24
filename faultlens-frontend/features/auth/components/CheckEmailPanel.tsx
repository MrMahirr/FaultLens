"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { AlertTriangle, CheckCircle2, MailCheck, RefreshCw } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { getApiErrorCode, getApiErrorMessage } from "@/shared/api/errors";
import { useResendVerificationMutation } from "@/features/auth/api/useAuthMutation";
import { AuthHeading } from "@/features/auth/components/AuthHeading";

const RESEND_COOLDOWN_SECONDS = 60;

interface CheckEmailPanelProps {
  email: string;
}

/**
 * Post-registration confirmation panel with resend action and cooldown (P11 / A7).
 *
 * Accessibility: the heading takes focus on mount; ONE persistent, visually hidden polite live
 * node announces "sent again" once and "you can resend now" when the cooldown ends. The visible
 * countdown is hidden from assistive tech (it would otherwise re-announce every second) and the
 * resend button stays focusable during the cooldown (`aria-disabled`, not `disabled`).
 */
export function CheckEmailPanel({ email }: CheckEmailPanelProps) {
  const t = useTranslations("auth.checkEmail");
  const resendMutation = useResendVerificationMutation();
  const [cooldownUntil, setCooldownUntil] = useState<number | null>(null);
  const [now, setNow] = useState(() => Date.now());
  const [announcement, setAnnouncement] = useState("");
  const [resent, setResent] = useState(false);

  const secondsLeft = cooldownUntil ? Math.max(0, Math.ceil((cooldownUntil - now) / 1000)) : 0;
  const coolingDown = secondsLeft > 0;
  const blocked = coolingDown || resendMutation.isPending;

  useEffect(() => {
    if (!cooldownUntil) return;
    const id = setInterval(() => {
      const current = Date.now();
      setNow(current);
      if (current >= cooldownUntil) {
        setCooldownUntil(null);
        setAnnouncement(t("resendReady"));
      }
    }, 1000);
    return () => clearInterval(id);
  }, [cooldownUntil, t]);

  const handleResend = () => {
    if (blocked) return;
    setResent(false);
    setAnnouncement("");
    resendMutation.mutate(
      { email },
      {
        onSuccess: () => {
          setResent(true);
          setAnnouncement(t("resent"));
          const start = Date.now();
          setNow(start);
          setCooldownUntil(start + RESEND_COOLDOWN_SECONDS * 1000);
        },
      },
    );
  };

  const errorMessage = (() => {
    if (!resendMutation.isError) return null;
    const code = getApiErrorCode(resendMutation.error);
    if (code === "RATE_LIMITED") return t("rateLimited");
    return getApiErrorMessage(resendMutation.error, t("failed"));
  })();

  return (
    <div className="stack gap-5">
      <div className="stack gap-2">
        <span
          className="inline-flex items-center justify-center w-10 h-10 rounded-[var(--r-sm)] border border-[var(--line-2)] bg-[var(--surface)] text-accent"
          aria-hidden="true"
        >
          <MailCheck size={18} />
        </span>
        <AuthHeading>{t("title")}</AuthHeading>
        <p className="small t2">{t("subtitle", { email })}</p>
        <p className="xs t3 leading-relaxed">{t("instructions")}</p>
      </div>

      <span className="sr" role="status" aria-live="polite" aria-atomic="true">
        {announcement}
      </span>

      {resent && (
        <div className="banner c-ok">
          <CheckCircle2 size={14} aria-hidden="true" />
          <p>{t("resent")}</p>
        </div>
      )}

      {errorMessage && (
        <div className="banner c-crit" role="alert">
          <AlertTriangle size={14} aria-hidden="true" />
          <p>{errorMessage}</p>
        </div>
      )}

      <Button
        type="button"
        variant="secondary"
        size="lg"
        fullWidth
        aria-disabled={blocked || undefined}
        aria-busy={resendMutation.isPending || undefined}
        className={blocked ? "opacity-60 cursor-not-allowed" : undefined}
        onClick={handleResend}
        icon={
          resendMutation.isPending ? (
            <span className="spinner" aria-hidden="true" />
          ) : (
            <RefreshCw size={15} aria-hidden="true" />
          )
        }
      >
        <span className="sr">{t("resend")}</span>
        <span aria-hidden="true">
          {coolingDown ? t("resendCooldown", { seconds: secondsLeft }) : t("resend")}
        </span>
      </Button>

      <p className="xs t3 text-center">
        <Link href="/login" className="link">
          {t("backToLogin")}
        </Link>
      </p>
    </div>
  );
}
