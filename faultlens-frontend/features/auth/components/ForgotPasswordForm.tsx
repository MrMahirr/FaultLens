"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { z } from "zod";
import { useTranslations } from "next-intl";
import { AnimatePresence, motion } from "framer-motion";
import { AlertTriangle, CheckCircle2, KeyRound, MailCheck, RefreshCw, Send } from "lucide-react";
import { Input } from "@/shared/components/ui/Input";
import { Button } from "@/shared/components/ui/Button";
import { useValidationMessage } from "@/shared/hooks/useValidationMessage";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { getApiErrorCode, getApiErrorMessage } from "@/shared/api/errors";
import { useForgotPasswordMutation } from "@/features/auth/api/useAuthMutation";
import { AuthHeading } from "@/features/auth/components/AuthHeading";

const RESEND_COOLDOWN_SECONDS = 60;
const TRANSITION = { duration: 0.2, ease: [0.2, 0, 0, 1] as const };

const forgotSchema = z.object({
  email: z.string().trim().min(1, "emailRequired").email("emailInvalid"),
});

type ForgotFormData = z.infer<typeof forgotSchema>;

/**
 * Forgot-password request form and anti-enumeration confirmation panel (P11 / 14).
 *
 * Accessibility: each state mounts its own focusable AuthHeading; resend cooldown announcements
 * flow through one persistent visually hidden polite live node while the visible second counter
 * is hidden from assistive tech, and the resend button stays focusable via aria-disabled.
 */
export function ForgotPasswordForm() {
  const t = useTranslations("auth.forgotPassword");
  const v = useValidationMessage();
  const motionAllowed = useMotionAllowed();
  const forgotMutation = useForgotPasswordMutation();

  const [submittedEmail, setSubmittedEmail] = useState<string | null>(null);
  const [cooldownUntil, setCooldownUntil] = useState<number | null>(null);
  const [now, setNow] = useState(() => Date.now());
  const [announcement, setAnnouncement] = useState("");
  const [resent, setResent] = useState(false);

  const secondsLeft = cooldownUntil ? Math.max(0, Math.ceil((cooldownUntil - now) / 1000)) : 0;
  const coolingDown = secondsLeft > 0;
  const resendBlocked = coolingDown || forgotMutation.isPending;

  useEffect(() => {
    if (!cooldownUntil) return;
    const id = setInterval(() => {
      const current = Date.now();
      setNow(current);
      if (current >= cooldownUntil) {
        setCooldownUntil(null);
        setAnnouncement(t("sent.resendReady"));
      }
    }, 1000);
    return () => clearInterval(id);
  }, [cooldownUntil, t]);

  const {
    register,
    handleSubmit,
    reset,
    setFocus,
    formState: { errors },
  } = useForm<ForgotFormData>({
    resolver: zodResolver(forgotSchema),
    defaultValues: { email: "" },
  });

  const onSubmit = ({ email }: ForgotFormData) => {
    const normalized = email.trim().toLowerCase();
    forgotMutation.mutate(
      { email: normalized },
      {
        onSuccess: () => {
          setSubmittedEmail(normalized);
          setResent(false);
          setAnnouncement("");
          const start = Date.now();
          setNow(start);
          setCooldownUntil(start + RESEND_COOLDOWN_SECONDS * 1000);
        },
      },
    );
  };

  const handleResend = () => {
    if (!submittedEmail || resendBlocked) return;
    setResent(false);
    setAnnouncement("");
    forgotMutation.mutate(
      { email: submittedEmail },
      {
        onSuccess: () => {
          setResent(true);
          setAnnouncement(t("sent.resent"));
          const start = Date.now();
          setNow(start);
          setCooldownUntil(start + RESEND_COOLDOWN_SECONDS * 1000);
        },
      },
    );
  };

  const chooseDifferentEmail = () => {
    setSubmittedEmail(null);
    setCooldownUntil(null);
    setResent(false);
    setAnnouncement("");
    forgotMutation.reset();
    reset({ email: "" });
    queueMicrotask(() => setFocus("email"));
  };

  const errorMessage = (() => {
    if (!forgotMutation.isError) return null;
    const code = getApiErrorCode(forgotMutation.error);
    if (code === "RATE_LIMITED") return t("errors.rateLimited");
    if (code === "PASSWORD_RESET_DISABLED") return t("errors.disabled");
    return getApiErrorMessage(forgotMutation.error, t("errors.failed"));
  })();

  const motionProps = motionAllowed
    ? {
        initial: { opacity: 0, y: 6 },
        animate: { opacity: 1, y: 0 },
        exit: { opacity: 0, y: -4 },
        transition: TRANSITION,
      }
    : {
        initial: false as const,
        animate: { opacity: 1, y: 0 },
        exit: { opacity: 1, y: 0 },
        transition: { duration: 0 },
      };

  const viewKey = submittedEmail ? "sent" : "form";

  return (
    <AnimatePresence mode="wait">
      <motion.div key={viewKey} className="stack gap-5" {...motionProps}>
        {!submittedEmail ? (
          <form onSubmit={handleSubmit(onSubmit)} className="stack gap-5" noValidate>
            <div className="stack gap-2">
              <span
                className="inline-flex items-center justify-center w-10 h-10 rounded-[var(--r-sm)] border border-[var(--line-2)] bg-[var(--surface)] text-accent"
                aria-hidden="true"
              >
                <KeyRound size={18} />
              </span>
              <AuthHeading>{t("title")}</AuthHeading>
              <p className="small t3">{t("subtitle")}</p>
            </div>

            <Input
              label={t("email")}
              type="email"
              autoComplete="email"
              autoCapitalize="none"
              spellCheck={false}
              autoFocus
              required
              error={v(errors.email?.message)}
              {...register("email")}
            />

            {errorMessage && (
              <div className="banner c-crit" role="alert">
                <AlertTriangle size={14} aria-hidden="true" />
                <p>{errorMessage}</p>
              </div>
            )}

            <Button
              type="submit"
              variant="primary"
              size="lg"
              fullWidth
              loading={forgotMutation.isPending}
              icon={<Send size={15} aria-hidden="true" />}
            >
              {forgotMutation.isPending ? t("submitting") : t("submit")}
            </Button>

            <p className="xs t3 leading-relaxed">{t("managedHint")}</p>
          </form>
        ) : (
          <div className="stack gap-5">
            <div className="stack gap-2">
              <span
                className="inline-flex items-center justify-center w-10 h-10 rounded-[var(--r-sm)] border border-[var(--line-2)] bg-[var(--surface)] text-accent"
                aria-hidden="true"
              >
                <MailCheck size={18} />
              </span>
              <AuthHeading>{t("sent.title")}</AuthHeading>
              <p className="small t2">{t("sent.subtitle", { email: submittedEmail })}</p>
              <p className="xs t3 leading-relaxed">{t("sent.instructions")}</p>
            </div>

            <span className="sr" role="status" aria-live="polite" aria-atomic="true">
              {announcement}
            </span>

            {resent && (
              <div className="banner c-ok">
                <CheckCircle2 size={14} aria-hidden="true" />
                <p>{t("sent.resent")}</p>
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
              aria-disabled={resendBlocked || undefined}
              aria-busy={forgotMutation.isPending || undefined}
              className={resendBlocked ? "opacity-60 cursor-not-allowed" : undefined}
              onClick={handleResend}
              icon={
                forgotMutation.isPending ? (
                  <span className="spinner" aria-hidden="true" />
                ) : (
                  <RefreshCw size={15} aria-hidden="true" />
                )
              }
            >
              <span className="sr">{t("sent.resend")}</span>
              <span aria-hidden="true">
                {coolingDown
                  ? t("sent.resendCooldown", { seconds: secondsLeft })
                  : t("sent.resend")}
              </span>
            </Button>

            <button type="button" className="link xs text-center" onClick={chooseDifferentEmail}>
              {t("sent.differentAddress")}
            </button>
          </div>
        )}

        <p className="xs t3 text-center pt-2 border-t border-[var(--line)]">
          <Link href="/login" className="link">
            {t("backToLogin")}
          </Link>
        </p>
      </motion.div>
    </AnimatePresence>
  );
}
