"use client";

import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { z } from "zod";
import { useTranslations } from "next-intl";
import { AnimatePresence, motion } from "framer-motion";
import {
  AlertTriangle,
  ArrowRight,
  CheckCircle2,
  Clock,
  LogIn,
  MailCheck,
  RefreshCw,
  ShieldCheck,
} from "lucide-react";
import { Input } from "@/shared/components/ui/Input";
import { PasswordInput } from "@/shared/components/ui/PasswordInput";
import { Button } from "@/shared/components/ui/Button";
import { useValidationMessage } from "@/shared/hooks/useValidationMessage";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { getApiErrorCode, getApiErrorMessage } from "@/shared/api/errors";
import {
  useResendVerificationMutation,
  useVerifyEmailMutation,
} from "@/features/auth/api/useAuthMutation";
import { AuthHeading } from "@/features/auth/components/AuthHeading";

type VerifyState = "ready" | "verified" | "missing" | "expired" | "already_verified" | "invalid";

/** Delay before the verified state forwards to the app (the Continue button skips it). */
const REDIRECT_DELAY_MS = 1200;

const resendSchema = z.object({
  email: z.string().trim().min(1, "emailRequired").email("emailInvalid"),
});
type ResendFormData = z.infer<typeof resendSchema>;

const verifySchema = z.object({
  password: z.string().min(1, "passwordRequired"),
});
type VerifyFormData = z.infer<typeof verifySchema>;

function readTokenFromHash(): string | null {
  if (typeof window === "undefined") return null;
  const hash = window.location.hash;
  if (!hash || hash.length <= 1) return null;
  const params = new URLSearchParams(hash.slice(1));
  const token = params.get("token")?.trim();
  return token ? token : null;
}

const TRANSITION = { duration: 0.2, ease: [0.2, 0, 0, 1] as const };

/** Only these backend codes mean the link itself is unusable; everything else is retryable. */
const TOKEN_STATE_BY_CODE: Record<string, VerifyState> = {
  TOKEN_EXPIRED: "expired",
  ALREADY_VERIFIED: "already_verified",
  INVALID_TOKEN: "invalid",
};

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

/** Request a fresh verification e-mail (expired / invalid / missing link states). */
function ResendVerificationInlineForm() {
  const t = useTranslations("auth.verifyEmail.resendSection");
  const v = useValidationMessage();
  const resendMutation = useResendVerificationMutation();
  const [sent, setSent] = useState(false);

  const {
    register,
    handleSubmit,
    reset,
    setFocus,
    formState: { errors },
  } = useForm<ResendFormData>({
    resolver: zodResolver(resendSchema),
    defaultValues: { email: "" },
  });

  const onSubmit = ({ email }: ResendFormData) => {
    // Clearing first makes the persistent live node re-announce an identical confirmation.
    setSent(false);
    resendMutation.mutate({ email: email.toLowerCase() }, { onSuccess: () => setSent(true) });
  };

  const chooseDifferentAddress = () => {
    setSent(false);
    resendMutation.reset();
    reset({ email: "" });
    // After the re-render that drops the confirmation banner (which held the clicked link).
    queueMicrotask(() => setFocus("email"));
  };

  const errorMessage = (() => {
    if (!resendMutation.isError) return null;
    const code = getApiErrorCode(resendMutation.error);
    if (code === "RATE_LIMITED") return t("rateLimited");
    if (code === "REGISTRATION_DISABLED") return t("disabled");
    return getApiErrorMessage(resendMutation.error, t("failed"));
  })();

  return (
    <form
      onSubmit={handleSubmit(onSubmit)}
      className="stack gap-3 pt-4 border-t border-[var(--line)]"
      noValidate
    >
      <p className="h3">{t("title")}</p>

      <Input
        label={t("emailLabel")}
        type="email"
        autoComplete="email"
        autoCapitalize="none"
        spellCheck={false}
        required
        error={v(errors.email?.message)}
        {...register("email")}
      />

      <span className="sr" role="status" aria-live="polite" aria-atomic="true">
        {sent ? t("sent") : ""}
      </span>

      {sent && (
        <div className="banner c-ok">
          <CheckCircle2 size={14} aria-hidden="true" />
          <div className="stack gap-1">
            <p>{t("sent")}</p>
            <button type="button" className="link xs text-left" onClick={chooseDifferentAddress}>
              {t("differentAddress")}
            </button>
          </div>
        </div>
      )}

      {errorMessage && (
        <div className="banner c-crit" role="alert">
          <AlertTriangle size={14} aria-hidden="true" />
          <p>{errorMessage}</p>
        </div>
      )}

      <Button
        type="submit"
        variant="secondary"
        size="md"
        fullWidth
        loading={resendMutation.isPending}
        icon={<RefreshCw size={14} aria-hidden="true" />}
      >
        {t("submit")}
      </Button>
    </form>
  );
}

interface VerifyEmailPanelProps {
  /** Optional token override (primarily for tests); normally read from window.location.hash. */
  initialToken?: string | null;
}

/**
 * Button-driven e-mail verification panel (P11 / A5, A7).
 *
 * Reads `#token=...` from the URL fragment on mount, strips it from browser history, and waits
 * for an explicit submit so mail security scanners never consume the single-use token. The
 * password chosen at registration is required (pre-hijack defence): a wrong password keeps the
 * token and the ready state, a generic message never reveals the username.
 *
 * Only explicit token error codes (expired / already verified / invalid) leave the ready state;
 * network, 5xx and 429 failures stay on the form with a retryable banner and the token kept.
 */
export function VerifyEmailPanel({ initialToken }: VerifyEmailPanelProps) {
  const t = useTranslations("auth.verifyEmail");
  const v = useValidationMessage();
  const router = useRouter();
  const motionAllowed = useMotionAllowed();
  const verifyMutation = useVerifyEmailMutation();
  const redirectTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  const [token] = useState<string | null>(() => {
    if (initialToken !== undefined) return initialToken;
    return readTokenFromHash();
  });
  const [state, setState] = useState<VerifyState>(token ? "ready" : "missing");
  const [bannerError, setBannerError] = useState<string | null>(null);

  const {
    register,
    handleSubmit,
    setError,
    formState: { errors },
  } = useForm<VerifyFormData>({
    resolver: zodResolver(verifySchema),
    defaultValues: { password: "" },
  });

  useEffect(() => {
    if (initialToken === undefined && readTokenFromHash()) {
      window.history.replaceState(null, "", window.location.pathname + window.location.search);
    }
  }, [initialToken]);

  useEffect(() => {
    // Reduced motion / motion off: no timed redirect, the Continue button is the only way on.
    if (state !== "verified" || !motionAllowed) return;
    redirectTimer.current = setTimeout(() => router.replace("/dashboard"), REDIRECT_DELAY_MS);
    return () => {
      if (redirectTimer.current) clearTimeout(redirectTimer.current);
    };
  }, [state, motionAllowed, router]);

  const onSubmit = ({ password }: VerifyFormData) => {
    if (!token || verifyMutation.isPending) return;
    setBannerError(null);
    verifyMutation.mutate(
      { token, password },
      {
        onSuccess: () => setState("verified"),
        onError: (error) => {
          const code = getApiErrorCode(error);
          const tokenState = code ? TOKEN_STATE_BY_CODE[code] : undefined;
          if (tokenState) {
            setState(tokenState);
            return;
          }
          if (code === "VERIFICATION_FAILED") {
            setError(
              "password",
              { type: "server", message: t("errors.wrongPassword") },
              { shouldFocus: true },
            );
            return;
          }
          if (code === "LOGIN_LOCKED" || code === "RATE_LIMITED") {
            setBannerError(t("errors.rateLimited"));
            return;
          }
          if (code === "REGISTRATION_DISABLED") {
            setBannerError(t("errors.disabled"));
            return;
          }
          // Network failure, 5xx or anything unexpected: the link may still be fine.
          setBannerError(t("errors.retry"));
        },
      },
    );
  };

  const continueNow = () => {
    if (redirectTimer.current) clearTimeout(redirectTimer.current);
    router.replace("/dashboard");
  };

  const passwordError = errors.password
    ? errors.password.type === "server"
      ? errors.password.message
      : v(errors.password.message)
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

            <PasswordInput
              label={t("password.label")}
              hint={t("password.hint")}
              autoComplete="current-password"
              required
              error={passwordError}
              {...register("password")}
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
              loading={verifyMutation.isPending}
              icon={<MailCheck size={16} aria-hidden="true" />}
            >
              {verifyMutation.isPending ? t("verifying") : t("confirmButton")}
            </Button>

            <p className="xs t3">{t("notYou")}</p>
          </form>
        )}

        {state === "verified" && (
          <>
            <div className="stack gap-2">
              <StateIcon>
                <CheckCircle2 size={18} />
              </StateIcon>
              <AuthHeading>{t("verified.title")}</AuthHeading>
              <p className="small t3">
                {motionAllowed ? t("verified.description") : t("verified.descriptionManual")}
              </p>
            </div>
            <Button
              type="button"
              variant="primary"
              size="lg"
              fullWidth
              icon={<ArrowRight size={16} aria-hidden="true" />}
              iconPosition="right"
              onClick={continueNow}
            >
              {t("verified.continue")}
            </Button>
          </>
        )}

        {state === "already_verified" && (
          <>
            <div className="stack gap-2">
              <StateIcon>
                <CheckCircle2 size={18} />
              </StateIcon>
              <AuthHeading>{t("alreadyVerified.title")}</AuthHeading>
              <p className="small t3">{t("alreadyVerified.description")}</p>
            </div>
            <Link href="/login" className="btn btn-primary w-full justify-center">
              <LogIn size={16} aria-hidden="true" />
              {t("alreadyVerified.signIn")}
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
            <ResendVerificationInlineForm />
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
            <ResendVerificationInlineForm />
          </>
        )}

        {state === "missing" && (
          <>
            <div className="stack gap-2">
              <AuthHeading>{t("missingToken.title")}</AuthHeading>
              <p className="small t3">{t("missingToken.description")}</p>
            </div>
            <ResendVerificationInlineForm />
          </>
        )}

        {state !== "verified" && state !== "already_verified" && (
          <p className="xs t3 text-center">
            <Link href="/login" className="link">
              {t("backToLogin")}
            </Link>
          </p>
        )}
      </motion.div>
    </AnimatePresence>
  );
}
