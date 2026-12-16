"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { useTranslations } from "next-intl";
import { AnimatePresence, motion } from "framer-motion";
import { AlertTriangle, CheckCircle2, Clock, LogIn, MailCheck, Settings } from "lucide-react";
import { Button } from "@/shared/components/ui/Button";
import { useMotionAllowed } from "@/shared/hooks/useMotionAllowed";
import { getApiErrorCode } from "@/shared/api/errors";
import { useAuthStore } from "@/features/auth/store/auth.store";
import { useConfirmEmailMutation } from "@/features/auth/api/useAuthMutation";
import { AuthHeading } from "@/features/auth/components/AuthHeading";

type ConfirmState = "ready" | "confirmed" | "missing" | "expired" | "already_verified" | "invalid";

function readTokenFromHash(): string | null {
  if (typeof window === "undefined") return null;
  const hash = window.location.hash;
  if (!hash || hash.length <= 1) return null;
  const params = new URLSearchParams(hash.slice(1));
  const token = params.get("token")?.trim();
  return token ? token : null;
}

const TRANSITION = { duration: 0.2, ease: [0.2, 0, 0, 1] as const };

const TOKEN_STATE_BY_CODE: Record<string, ConfirmState> = {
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

interface ConfirmEmailPanelProps {
  /** Optional token override (primarily for tests); normally read from window.location.hash. */
  initialToken?: string | null;
}

/**
 * Button-driven e-mail confirmation panel for already-activated accounts (P11 / 14).
 *
 * Reads `#token=...` from the URL fragment on mount, strips it from browser history, and waits
 * for an explicit click so link-scanning proxies cannot burn the single-use token. Works whether
 * the caller is signed in or not and NEVER signs anyone in.
 */
export function ConfirmEmailPanel({ initialToken }: ConfirmEmailPanelProps) {
  const t = useTranslations("auth.confirmEmail");
  const motionAllowed = useMotionAllowed();
  const isSignedIn = useAuthStore((state) => state.user !== null);
  const confirmMutation = useConfirmEmailMutation();

  const [token] = useState<string | null>(() => {
    if (initialToken !== undefined) return initialToken;
    return readTokenFromHash();
  });
  const [state, setState] = useState<ConfirmState>(token ? "ready" : "missing");
  const [bannerError, setBannerError] = useState<string | null>(null);

  useEffect(() => {
    if (initialToken === undefined && readTokenFromHash()) {
      window.history.replaceState(null, "", window.location.pathname + window.location.search);
    }
  }, [initialToken]);

  const handleConfirm = () => {
    if (!token || confirmMutation.isPending) return;
    setBannerError(null);
    confirmMutation.mutate(
      { token },
      {
        onSuccess: () => setState("confirmed"),
        onError: (error) => {
          const code = getApiErrorCode(error);
          const tokenState = code ? TOKEN_STATE_BY_CODE[code] : undefined;
          if (tokenState) {
            setState(tokenState);
            return;
          }
          if (code === "RATE_LIMITED") {
            setBannerError(t("errors.rateLimited"));
            return;
          }
          setBannerError(t("errors.retry"));
        },
      },
    );
  };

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
          <>
            <div className="stack gap-2">
              <StateIcon>
                <MailCheck size={18} />
              </StateIcon>
              <AuthHeading>{t("title")}</AuthHeading>
              <p className="small t3">{t("subtitle")}</p>
            </div>

            {bannerError && (
              <div className="banner c-crit" role="alert">
                <AlertTriangle size={14} aria-hidden="true" />
                <p>{bannerError}</p>
              </div>
            )}

            <Button
              type="button"
              variant="primary"
              size="lg"
              fullWidth
              loading={confirmMutation.isPending}
              icon={<MailCheck size={16} aria-hidden="true" />}
              onClick={handleConfirm}
            >
              {confirmMutation.isPending ? t("confirming") : t("confirmButton")}
            </Button>
          </>
        )}

        {state === "confirmed" && (
          <>
            <div className="stack gap-2">
              <StateIcon>
                <CheckCircle2 size={18} />
              </StateIcon>
              <AuthHeading>{t("confirmed.title")}</AuthHeading>
              <p className="small t3">{t("confirmed.description")}</p>
            </div>
            {isSignedIn ? (
              <Link href="/account?tab=account" className="btn btn-primary w-full justify-center">
                <Settings size={16} aria-hidden="true" />
                {t("confirmed.goToAccount")}
              </Link>
            ) : (
              <Link href="/login" className="btn btn-primary w-full justify-center">
                <LogIn size={16} aria-hidden="true" />
                {t("confirmed.signIn")}
              </Link>
            )}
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
            {isSignedIn ? (
              <Link href="/account?tab=account" className="btn btn-primary w-full justify-center">
                <Settings size={16} aria-hidden="true" />
                {t("alreadyVerified.goToAccount")}
              </Link>
            ) : (
              <Link href="/login" className="btn btn-primary w-full justify-center">
                <LogIn size={16} aria-hidden="true" />
                {t("alreadyVerified.signIn")}
              </Link>
            )}
          </>
        )}

        {state === "expired" && (
          <div className="stack gap-2">
            <StateIcon>
              <Clock size={18} />
            </StateIcon>
            <AuthHeading>{t("expired.title")}</AuthHeading>
            <p className="small t3">{t("expired.description")}</p>
          </div>
        )}

        {state === "invalid" && (
          <div className="stack gap-2">
            <StateIcon>
              <AlertTriangle size={18} />
            </StateIcon>
            <AuthHeading>{t("invalid.title")}</AuthHeading>
            <p className="small t3">{t("invalid.description")}</p>
          </div>
        )}

        {state === "missing" && (
          <div className="stack gap-2">
            <AuthHeading>{t("missingToken.title")}</AuthHeading>
            <p className="small t3">{t("missingToken.description")}</p>
          </div>
        )}

        {state !== "confirmed" && state !== "already_verified" && (
          <p className="xs t3 text-center">
            {isSignedIn ? (
              <Link href="/account?tab=account" className="link">
                {t("goToAccount")}
              </Link>
            ) : (
              <Link href="/login" className="link">
                {t("backToLogin")}
              </Link>
            )}
          </p>
        )}
      </motion.div>
    </AnimatePresence>
  );
}
