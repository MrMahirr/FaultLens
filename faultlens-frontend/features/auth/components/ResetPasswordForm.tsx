"use client";

import { useEffect, useId, useState } from "react";
import Link from "next/link";
import { useForm, useWatch } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { z } from "zod";
import { useTranslations } from "next-intl";
import { AnimatePresence, motion } from "framer-motion";
import { AlertTriangle, CheckCircle2, Clock, KeyRound, LogIn, ShieldCheck } from "lucide-react";
import { PasswordInput } from "@/shared/components/ui/PasswordInput";
import { Button } from "@/shared/components/ui/Button";
import { useValidationMessage } from "@/shared/hooks/useValidationMessage";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { getApiErrorCode } from "@/shared/api/errors";
import { useResetPasswordMutation } from "@/features/auth/api/useAuthMutation";
import { AuthHeading } from "@/features/auth/components/AuthHeading";
import { PasswordStrength } from "@/features/auth/components/PasswordStrength";
import {
  MAX_PASSWORD_BYTES,
  MIN_PASSWORD_LENGTH,
  utf8ByteLength,
} from "@/features/auth/lib/validation";

type ResetState = "ready" | "success" | "missing" | "expired" | "invalid";

const TRANSITION = { duration: 0.2, ease: [0.2, 0, 0, 1] as const };

const TOKEN_STATE_BY_CODE: Record<string, ResetState> = {
  TOKEN_EXPIRED: "expired",
  INVALID_TOKEN: "invalid",
};

const resetSchema = z
  .object({
    newPassword: z
      .string()
      .min(MIN_PASSWORD_LENGTH, "newPasswordMin")
      .refine((value) => utf8ByteLength(value) <= MAX_PASSWORD_BYTES, "passwordMaxBytes"),
    confirmPassword: z.string().min(1, "passwordRequired"),
  })
  .refine((data) => data.newPassword === data.confirmPassword, {
    message: "passwordMismatch",
    path: ["confirmPassword"],
  });

type ResetFormData = z.infer<typeof resetSchema>;

function readTokenFromHash(): string | null {
  if (typeof window === "undefined") return null;
  const hash = window.location.hash;
  if (!hash || hash.length <= 1) return null;
  const params = new URLSearchParams(hash.slice(1));
  const token = params.get("token")?.trim();
  return token ? token : null;
}

function StateIcon({ children }: { children: React.ReactNode }) {
  return (
    <span
      className="inline-flex items-center justify-center w-10 h-10 rounded-[var(--r-sm)] border border-[var(--line-2)] bg-[var(--surface)] text-accent"
      aria-hidden="true"
    >
      {children}
    </span>
  );
}

interface ResetPasswordFormProps {
  /** Optional token override (primarily for tests); normally read from window.location.hash. */
  initialToken?: string | null;
}

/**
 * Fragment-token password reset panel (P11 / 14).
 *
 * Reads `#token=...` from the URL fragment on mount, strips it from browser history so it is never
 * left in the address bar or referer, validates against the shared PasswordStrength / 72-byte
 * policy, and submits only on explicit user action. Network and 5xx errors stay on the form with
 * the token preserved so the user can retry without requesting a new link.
 */
export function ResetPasswordForm({ initialToken }: ResetPasswordFormProps) {
  const t = useTranslations("auth.resetPassword");
  const v = useValidationMessage();
  const motionAllowed = useMotionAllowed();
  const resetMutation = useResetPasswordMutation();
  const rulesId = useId();

  const [token] = useState<string | null>(() => {
    if (initialToken !== undefined) return initialToken;
    return readTokenFromHash();
  });
  const [state, setState] = useState<ResetState>(token ? "ready" : "missing");
  const [bannerError, setBannerError] = useState<string | null>(null);

  const {
    register,
    handleSubmit,
    control,
    setError,
    formState: { errors },
  } = useForm<ResetFormData>({
    resolver: zodResolver(resetSchema),
    defaultValues: { newPassword: "", confirmPassword: "" },
  });

  const newPassword = useWatch({ control, name: "newPassword" }) ?? "";

  useEffect(() => {
    if (initialToken === undefined && readTokenFromHash()) {
      window.history.replaceState(null, "", window.location.pathname + window.location.search);
    }
  }, [initialToken]);

  const onSubmit = ({ newPassword: password }: ResetFormData) => {
    if (!token || resetMutation.isPending) return;
    setBannerError(null);
    resetMutation.mutate(
      { token, newPassword: password },
      {
        onSuccess: () => setState("success"),
        onError: (error) => {
          const code = getApiErrorCode(error);
          const tokenState = code ? TOKEN_STATE_BY_CODE[code] : undefined;
          if (tokenState) {
            setState(tokenState);
            return;
          }
          if (code === "PASSWORD_TOO_SHORT") {
            setError(
              "newPassword",
              { type: "server", message: t("errors.passwordTooShort") },
              { shouldFocus: true },
            );
            return;
          }
          if (code === "PASSWORD_TOO_LONG") {
            setError(
              "newPassword",
              { type: "server", message: t("errors.passwordTooLong") },
              { shouldFocus: true },
            );
            return;
          }
          if (code === "RATE_LIMITED") {
            setBannerError(t("errors.rateLimited"));
            return;
          }
          if (code === "PASSWORD_RESET_DISABLED") {
            setBannerError(t("errors.disabled"));
            return;
          }
          setBannerError(t("errors.retry"));
        },
      },
    );
  };

  const newPasswordError = errors.newPassword
    ? errors.newPassword.type === "server"
      ? errors.newPassword.message
      : v(errors.newPassword.message)
    : undefined;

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

  return (
    <AnimatePresence mode="wait">
      <motion.div key={state} className="stack gap-5" {...motionProps}>
        {state === "ready" && (
          <form onSubmit={handleSubmit(onSubmit)} className="stack gap-5" noValidate>
            <div className="stack gap-2">
              <StateIcon>
                <ShieldCheck size={18} />
              </StateIcon>
              <AuthHeading>{t("title")}</AuthHeading>
              <p className="small t3">{t("subtitle")}</p>
            </div>

            <div className="stack gap-3">
              <PasswordInput
                label={t("newPassword")}
                autoComplete="new-password"
                aria-describedby={rulesId}
                required
                error={newPasswordError}
                {...register("newPassword")}
              />
              <PasswordStrength password={newPassword} id={rulesId} />
            </div>

            <PasswordInput
              label={t("confirmPassword")}
              autoComplete="new-password"
              required
              error={v(errors.confirmPassword?.message)}
              {...register("confirmPassword")}
            />

            {bannerError && (
              <div className="banner c-crit" role="alert">
                <AlertTriangle size={14} aria-hidden="true" />
                <p>{bannerError}</p>
              </div>
            )}

            <Button
              type="submit"
              variant="primary"
              size="lg"
              fullWidth
              loading={resetMutation.isPending}
              icon={<KeyRound size={16} aria-hidden="true" />}
            >
              {resetMutation.isPending ? t("submitting") : t("submit")}
            </Button>
          </form>
        )}

        {state === "success" && (
          <>
            <div className="stack gap-2">
              <StateIcon>
                <CheckCircle2 size={18} />
              </StateIcon>
              <AuthHeading>{t("success.title")}</AuthHeading>
              <p className="small t3">{t("success.description")}</p>
            </div>
            <Link href="/login" className="btn btn-primary w-full justify-center">
              <LogIn size={16} aria-hidden="true" />
              {t("success.signIn")}
            </Link>
          </>
        )}

        {state === "expired" && (
          <>
            <div className="stack gap-2">
              <StateIcon>
                <Clock size={18} />
              </StateIcon>
              <AuthHeading>{t("expired.title")}</AuthHeading>
              <p className="small t3">{t("expired.description")}</p>
            </div>
            <Link href="/forgot-password" className="btn btn-primary w-full justify-center">
              {t("requestNew")}
            </Link>
          </>
        )}

        {state === "invalid" && (
          <>
            <div className="stack gap-2">
              <StateIcon>
                <AlertTriangle size={18} />
              </StateIcon>
              <AuthHeading>{t("invalid.title")}</AuthHeading>
              <p className="small t3">{t("invalid.description")}</p>
            </div>
            <Link href="/forgot-password" className="btn btn-primary w-full justify-center">
              {t("requestNew")}
            </Link>
          </>
        )}

        {state === "missing" && (
          <>
            <div className="stack gap-2">
              <StateIcon>
                <AlertTriangle size={18} />
              </StateIcon>
              <AuthHeading>{t("missingToken.title")}</AuthHeading>
              <p className="small t3">{t("missingToken.description")}</p>
            </div>
            <Link href="/forgot-password" className="btn btn-primary w-full justify-center">
              {t("requestNew")}
            </Link>
          </>
        )}

        {state !== "success" && (
          <p className="xs t3 text-center pt-2 border-t border-[var(--line)]">
            <Link href="/login" className="link">
              {t("backToLogin")}
            </Link>
          </p>
        )}
      </motion.div>
    </AnimatePresence>
  );
}
